#!/usr/bin/env python3
"""R-60 through R-69 regression contracts using stdlib unittest."""
import contextlib
import hashlib
import io
import json
import math
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import textwrap
from types import SimpleNamespace
import unittest
from unittest import mock

import numpy as np

ROOT = Path(__file__).resolve().parents[2]
TOOLS = ROOT / "tools"
sys.path.insert(0, str(TOOLS))

import anchor_fit  # noqa: E402
import anchor_opt  # noqa: E402
import emotion_diag  # noqa: E402
import emotion_mirror  # noqa: E402
import emotion_sim  # noqa: E402
import release_verify  # noqa: E402


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def reject_json_constant(value):
    raise AssertionError("non-finite JSON constant: %s" % value)


def create_music_db(path):
    conn = sqlite3.connect(path)
    conn.execute(
        "CREATE TABLE songs ("
        "id INTEGER PRIMARY KEY, title TEXT, artist TEXT, album TEXT)"
    )
    conn.execute(
        "CREATE TABLE song_emotions ("
        "songId INTEGER, valence REAL, arousal REAL, curveJson TEXT, "
        "peakSec INTEGER, windowsAnalyzed INTEGER, durationSec INTEGER, "
        "modelVersion TEXT, vocalScore REAL, userValence REAL, "
        "userArousal REAL, userTags TEXT)"
    )
    conn.commit()
    conn.close()


def insert_song(
    path,
    song_id,
    model_version,
    artist,
    curve,
    valence=0.2,
    arousal=0.3,
    vocal_score=1.0,
):
    conn = sqlite3.connect(path)
    conn.execute(
        "INSERT INTO songs VALUES (?, ?, ?, ?)",
        (song_id, "song-%s" % song_id, artist, "album"),
    )
    conn.execute(
        "INSERT INTO song_emotions VALUES (?, ?, ?, ?, 0, ?, 20, ?, ?, NULL, NULL, NULL)",
        (
            song_id,
            valence,
            arousal,
            json.dumps(curve, allow_nan=False),
            len(curve) // 2,
            model_version,
            vocal_score,
        ),
    )
    conn.commit()
    conn.close()


def populate_diag_db(path, abstain=False):
    create_music_db(path)
    for index in range(12):
        model = (
            emotion_mirror.CURRENT_MODEL_VERSION
            if index < 10
            else emotion_mirror.V4_MODEL_VERSION
        )
        artist = "artist-a" if index < 5 else "artist-b" if index < 10 else "artist-v4"
        if abstain:
            curve = [0.0] * 8
            valence = 0.0
            arousal = 0.0
        else:
            valence = -0.6 + (index % 5) * 0.3
            arousal = -0.4 + (index % 4) * 0.25
            curve = []
            for window in range(4):
                curve.extend((valence + window * 0.03, arousal - window * 0.02))
        insert_song(
            path,
            index + 1,
            model,
            artist,
            curve,
            valence=valence,
            arousal=arousal,
        )


class ReleaseWorkflowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflow = (ROOT / ".github" / "workflows" / "release.yml").read_text(
            encoding="utf-8"
        )

    def test_tag_sha_concurrency_and_no_clobber_contracts(self):
        self.assertIn("concurrency:", self.workflow)
        self.assertIn("cancel-in-progress: false", self.workflow)
        self.assertIn("sha: ${{ steps.resolve.outputs.sha }}", self.workflow)
        self.assertIn("ref: ${{ needs.check.outputs.sha }}", self.workflow)
        self.assertIn('test "$(git rev-parse HEAD)" = "$PINNED_SHA"', self.workflow)
        self.assertIn('[ "$TAG" != "v$VERSION_NAME" ]', self.workflow)
        self.assertNotIn("--clobber", self.workflow)

    def test_final_apk_fields_are_independent_and_signature_is_not_piped(self):
        self.assertIn("--field versionName", self.workflow)
        self.assertIn("--field versionCode", self.workflow)
        self.assertIn('ACTUAL_VERSION_NAME" != "$EXPECTED_VERSION_NAME', self.workflow)
        self.assertIn('ACTUAL_VERSION_CODE" != "$EXPECTED_VERSION_CODE', self.workflow)
        self.assertIn("secrets.RELEASE_CERT_SHA256", self.workflow)
        self.assertIn("build-tools;36.0.0", self.workflow)
        self.assertIn("build-tools/36.0.0/apksigner", self.workflow)
        for line in self.workflow.splitlines():
            if "apksigner" in line.lower():
                self.assertNotIn("|", line)

    def test_badging_parser_handles_quotes_and_rejects_bad_records(self):
        record = (
            "package: name='cn.com.dcsgo.mihx' versionCode='57' "
            "versionName='3.17.0 beta'"
        )
        self.assertEqual("57", release_verify.parse_badging(record, "versionCode"))
        self.assertEqual("3.17.0 beta", release_verify.parse_badging(record, "versionName"))
        invalid_cases = (
            ("package: versionCode='5.7' versionName='1'", "versionCode"),
            ("package: versionCode='57'", "versionName"),
            ("package: versionCode='57' versionName='1'\n" + record, None),
            ("application-label:'missing-package'", None),
        )
        for text, field in invalid_cases:
            fields = (field,) if field else ("versionName", "versionCode")
            for selected_field in fields:
                with self.subTest(text=text, field=selected_field):
                    with self.assertRaises(ValueError):
                        release_verify.parse_badging(text, selected_field)

    def test_certificate_parser_requires_every_signer_to_match(self):
        expected = "ab" * 32
        output = "Signer #1 certificate SHA-256 digest: " + expected.upper()
        self.assertEqual([expected], release_verify.parse_certificate_digests(output))
        args = SimpleNamespace(
            expected_sha256=expected,
            apksigner="unused",
            apk="unused",
        )
        result = SimpleNamespace(returncode=0, stdout=output, stderr="")
        with mock.patch.object(release_verify, "_run", return_value=result):
            self.assertEqual(0, release_verify.certificate(args))
        other = "cd" * 32
        result.stdout = output + "\nSigner #2 certificate SHA-256 digest: " + other
        with mock.patch.object(release_verify, "_run", return_value=result):
            with self.assertRaises(ValueError):
                release_verify.certificate(args)
        for malformed in ("", "xyz", "aa"):
            with self.subTest(malformed=malformed):
                with self.assertRaises(ValueError):
                    release_verify._sha256(malformed, "test")


class SqliteSafetyTest(unittest.TestCase):
    def test_default_connection_is_readonly_and_original_hash_is_stable(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "music.db"
            create_music_db(path)
            before = sha256(path)
            conn = emotion_mirror.connect_readonly(path)
            self.assertEqual(1, conn.execute("PRAGMA query_only").fetchone()[0])
            with self.assertRaises(sqlite3.OperationalError):
                conn.execute("CREATE TABLE forbidden (value INTEGER)")
            conn.close()
            self.assertEqual(before, sha256(path))

    def test_missing_inputs_fail_without_creating_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            for function in (anchor_fit.load_curves, anchor_opt.load_windows):
                missing = Path(tmp) / (function.__name__ + ".db")
                with self.subTest(function=function.__name__):
                    with self.assertRaises(FileNotFoundError):
                        function(missing)
                    self.assertFalse(missing.exists())

    def test_no_tool_performs_implicit_checkpoint(self):
        for name in ("emotion_diag.py", "emotion_sim.py", "anchor_fit.py", "anchor_opt.py"):
            source = (TOOLS / name).read_text(encoding="utf-8")
            with self.subTest(name=name):
                self.assertIn("connect_readonly", source)
                self.assertNotIn("wal_checkpoint", source)
                self.assertNotIn("sqlite3.connect(db)", source)
                self.assertNotIn("sqlite3.connect(args.db)", source)


class MirrorAndSpecificationTest(unittest.TestCase):
    def test_v4_and_legacy_anchor_tables_are_complete_and_selected_exactly(self):
        expected_v4 = [
            (0.486, 0.492), (0.009, 0.607), (0.228, 0.277), (0.2, 0.3),
            (0.431, -0.124), (0.078, -0.733), (-0.744, -0.432),
            (-0.769, 0.590), (0.012, -0.310), (-0.774, -0.104),
        ]
        actual = [(group[1], group[2]) for group in emotion_mirror.V4_GROUPS]
        self.assertEqual(expected_v4, actual)
        self.assertIs(
            emotion_mirror.V4_GROUPS,
            emotion_mirror.groups_for(emotion_mirror.V4_MODEL_VERSION),
        )
        self.assertIs(
            emotion_mirror.GROUPS,
            emotion_mirror.groups_for(emotion_mirror.CURRENT_MODEL_VERSION),
        )
        self.assertIs(
            emotion_mirror.LEGACY_GROUPS,
            emotion_mirror.groups_for("yamnet-va-v4-rms-extra@x"),
        )

    def test_exact_and_escaped_like_filters(self):
        clause, params = emotion_mirror.model_version_filter("label@abcdef")
        self.assertEqual("modelVersion = ?", clause)
        self.assertEqual(("label@abcdef",), params)
        label = "a%b_c\\"
        clause, params = emotion_mirror.model_version_filter(label)
        self.assertEqual("modelVersion LIKE ? ESCAPE '\\'", clause)
        self.assertEqual((r"a\%b\_c\\@%",), params)
        conn = sqlite3.connect(":memory:")
        conn.execute("CREATE TABLE versions (modelVersion TEXT)")
        conn.executemany(
            "INSERT INTO versions VALUES (?)",
            [(r"a%b_c\@one",), (r"aXbYc\@two",), (r"a%b_c\evil",)],
        )
        rows = conn.execute("SELECT modelVersion FROM versions WHERE " + clause, params).fetchall()
        self.assertEqual([(r"a%b_c\@one",)], rows)
        with self.assertRaises(ValueError):
            emotion_mirror.model_version_filter("")
        with self.assertRaises(ValueError):
            emotion_mirror.model_version_filter("label", "modelVersion;DROP")

    def test_specification_rejects_each_numeric_and_identity_invariant(self):
        valid = (ROOT / "core" / "model" / "emotion_model_spec.properties").read_text(
            encoding="utf-8"
        )
        invalid_specs = (
            valid.replace("dbFloor = -30.0", "dbFloor = -5.0"),
            valid.replace("vCalScale = 0.85", "vCalScale = 0"),
            valid.replace("vocalCompThreshold = 0.010", "vocalCompThreshold = 1.1"),
            valid.replace("vCalBias = 0.25", "vCalBias = NaN"),
            valid.replace("label = yamnet-va-v5-vocal", "label = bad@label"),
            valid.replace("yamnetSha256 = ", "yamnetSha256 = broken-"),
            valid + "\ndbFloor = -20.0\n",
        )
        for text in invalid_specs:
            with self.subTest(text=text[-80:]):
                with mock.patch.object(emotion_mirror, "_read", return_value=text):
                    with self.assertRaises(RuntimeError):
                        emotion_mirror._parse_spec()

    def test_identity_is_128_bit_and_gradle_and_anchor_constant_match(self):
        self.assertEqual(32, len(emotion_mirror.PARAMS_FINGERPRINT))
        self.assertEqual(32, len(emotion_mirror.FINGERPRINT))
        self.assertRegex(emotion_mirror.FINGERPRINT, r"^[0-9a-f]{32}$")
        self.assertEqual(
            emotion_mirror.FINGERPRINT,
            emotion_mirror._sha256(emotion_mirror._FULL_MATERIAL)[:32],
        )
        gradle = (ROOT / "core" / "model" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("take(32)", gradle)
        self.assertNotIn("take(8)", gradle)
        kotlin = Path(emotion_mirror.KOTLIN_SRC).read_text(encoding="utf-8")
        self.assertIn(
            'ANCHORS_CALIBRATED_FOR = "%s"' % emotion_mirror.PARAMS_FINGERPRINT,
            kotlin,
        )

    def test_generated_crosscheck_requires_every_constant(self):
        lines = [
            'const val MODEL_VERSION = "%s"' % emotion_mirror.CURRENT_MODEL_VERSION,
            'const val PARAMS_FINGERPRINT = "%s"' % emotion_mirror.PARAMS_FINGERPRINT,
            'const val FINGERPRINT = "%s"' % emotion_mirror.FINGERPRINT,
            'const val LABEL = "%s"' % emotion_mirror.CURRENT_LABEL,
            "const val DB_FLOOR = -30.0",
            "const val DB_CEIL = -5.0",
            "const val V_CAL_BIAS = 0.25f",
            "const val V_CAL_SCALE = 0.85f",
            "const val VOCAL_COMP_SHIFT = 0.091f",
            "const val VOCAL_COMP_THRESHOLD = 0.010f",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Generated.kt"
            with mock.patch.object(emotion_mirror, "GENERATED_KOTLIN", str(path)):
                path.write_text("\n".join(lines), encoding="utf-8")
                emotion_mirror._cross_check_generated()
                for line in lines:
                    with self.subTest(missing=line):
                        path.write_text(
                            "\n".join(item for item in lines if item != line),
                            encoding="utf-8",
                        )
                        with self.assertRaises(RuntimeError):
                            emotion_mirror._cross_check_generated()

    def test_kotlin_mirror_rejects_incomplete_anchor_tables(self):
        source = Path(emotion_mirror.KOTLIN_SRC).read_text(encoding="utf-8")
        for line in (
            "            BRIGHT to (0.6f to 0.4f),\n",
            "            SAD to (-0.744f to -0.432f),\n",
        ):
            with self.subTest(line=line):
                self.assertIn(line, source)
                with mock.patch.object(
                    emotion_mirror, "_read", return_value=source.replace(line, "", 1)
                ):
                    with self.assertRaises(RuntimeError):
                        emotion_mirror._parse_kotlin()


class StatisticsBoundaryTest(unittest.TestCase):
    def test_correlations_empty_single_constant_and_nonfinite(self):
        for function in (emotion_diag.pearson, emotion_diag.spearman):
            with self.subTest(function=function.__name__):
                self.assertIsNone(function([], []))
                self.assertIsNone(function([1.0], [2.0]))
                self.assertIsNone(function([1.0, 1.0], [2.0, 3.0]))
                self.assertAlmostEqual(1.0, function([1, 2, 3], [2, 4, 6]))
                with self.assertRaises(ValueError):
                    function([1], [1, 2])
                with self.assertRaises(ValueError):
                    function([1, math.nan], [1, 2])
        encoded = json.dumps({"value": emotion_diag.pearson([], [])}, allow_nan=False)
        self.assertEqual('{"value": null}', encoded)

    def test_icc_empty_single_artist_constant_and_normal(self):
        self.assertIsNone(emotion_sim.artist_icc([], [], []))
        self.assertIsNone(emotion_sim.artist_icc([1, 2], ["a", "a"], [1, 2]))
        self.assertIsNone(
            emotion_sim.artist_icc([1, 2, 3, 4], ["a", "a", "b", "b"], [1, 1, 1, 1])
        )
        value = emotion_sim.artist_icc(
            [1, 2, 3, 4], ["a", "a", "b", "b"], [0.0, 0.2, 0.8, 1.0]
        )
        self.assertIsNotNone(value)
        self.assertTrue(math.isfinite(value))
        with self.assertRaises(ValueError):
            emotion_sim.artist_icc([1], [], [])

    def test_empty_abstention_spacing_offsets_and_bootstrap(self):
        self.assertEqual([], emotion_diag.groups_to_tags(np.array([-1, -1])))
        self.assertEqual(
            [-1, -1], emotion_diag.curve_to_groups([(0.0, 0.0), (0.1, 0.1)]).tolist()
        )
        self.assertIsNone(emotion_sim.half_split_agreement([], []))
        self.assertIsNone(emotion_sim.bootstrap_stability([], []))
        self.assertIsNone(emotion_sim.min_spacing_of([]))
        self.assertIsNone(emotion_sim.min_spacing_of([(0, 0)]))
        self.assertEqual(0.5, emotion_sim.min_spacing_of([(0, 0), (0.3, 0.4)]))
        self.assertEqual([None], emotion_sim.anchor_offsets([(0, 0)], None))
        with self.assertRaises(ValueError):
            emotion_sim.bootstrap_stability([], [], B=0)

    def test_kmeans_and_fit_boundaries(self):
        with self.assertRaises(ValueError):
            emotion_diag.kmeans(np.array([]), 1)
        with self.assertRaises(ValueError):
            emotion_diag.kmeans(np.array([[0.0]]), 2)
        x = np.linspace(-1, 1, 20)
        self.assertIsNone(anchor_fit.fit_linear(x, np.ones(20))[2])
        with self.assertRaises(ValueError):
            anchor_fit.fit_linear([1, 1], [2, 3])
        with self.assertRaises(ValueError):
            anchor_fit.fit_monotone([], [])
        with self.assertRaises(ValueError):
            anchor_fit.fit_monotone([0.1, 0.1], [0.2, 0.3])
        with self.assertRaises(ValueError):
            anchor_fit.map_valence([], [], 0.1)

    def test_anchor_opt_empty_and_skipped_song_indices(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "windows.db"
            create_music_db(path)
            insert_song(path, 1, emotion_mirror.CURRENT_MODEL_VERSION, "a", [0, 0])
            insert_song(
                path,
                2,
                emotion_mirror.CURRENT_MODEL_VERSION,
                "a",
                [0.1, 0.2, 0.3, 0.4],
            )
            values, arousal, indices, count, ids = anchor_opt.load_windows(path)
            self.assertEqual(1, count)
            self.assertEqual([2], ids)
            self.assertEqual([0, 0], indices.tolist())
            self.assertEqual(len(values), len(arousal))
            conn = sqlite3.connect(path)
            conn.execute("DELETE FROM song_emotions")
            conn.commit()
            conn.close()
            values, arousal, indices, count, ids = anchor_opt.load_windows(path)
            self.assertEqual((0, 0, 0, 0, []), (len(values), len(arousal), len(indices), count, ids))


class CommandLineIntegrationTest(unittest.TestCase):
    def run_diag(self, path, output, model=None):
        argv = ["emotion_diag.py", str(path), "--bootstrap", "1", "--out", str(output)]
        if model:
            argv.extend(("--model", model))
        with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(io.StringIO()):
            return emotion_diag.main()

    def test_diag_json_windows_and_model_filtered_icc(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "diag.db"
            output = Path(tmp) / "diag.json"
            populate_diag_db(path)
            before = sha256(path)
            self.assertEqual(
                0, self.run_diag(path, output, emotion_mirror.CURRENT_MODEL_VERSION)
            )
            self.assertTrue(output.is_file())
            self.assertEqual(before, sha256(path))
            report = json.loads(output.read_text(encoding="utf-8"), parse_constant=reject_json_constant)
            self.assertEqual(10, len(report["window_arrays"]))
            self.assertEqual(10, report["icc"]["valence"]["songs"])
            self.assertEqual(2, report["icc"]["valence"]["artists"])
            for song in report["window_arrays"]:
                lengths = {
                    len(song[key])
                    for key in ("raw_valence", "raw_arousal", "valence", "arousal", "groups")
                }
                self.assertEqual({4}, lengths)

    def test_diag_all_abstained_windows_produce_strict_json(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "abstain.db"
            output = Path(tmp) / "abstain.json"
            populate_diag_db(path, abstain=True)
            self.assertEqual(0, self.run_diag(path, output))
            report = json.loads(output.read_text(encoding="utf-8"), parse_constant=reject_json_constant)
            self.assertTrue(report["window_arrays"])
            for song in report["window_arrays"]:
                self.assertEqual([-1] * 4, song["groups"])

    def test_sim_out_success_and_incompatible_combinations(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "sim.db"
            output = Path(tmp) / "sim.md"
            create_music_db(path)
            for song_id in (1, 2):
                insert_song(
                    path,
                    song_id,
                    emotion_mirror.CURRENT_MODEL_VERSION,
                    "artist-%s" % song_id,
                    [0.2, 0.3, 0.4, 0.2, -0.2, -0.3, 0.1, 0.2],
                )
            before = sha256(path)
            argv = [
                "emotion_sim.py", "--db", str(path), "--audio", tmp,
                "--full-library", "--only-no-a", "--out", str(output),
            ]
            with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, emotion_sim.main())
            self.assertTrue(output.is_file())
            self.assertIn("不A+B1+C", output.read_text(encoding="utf-8"))
            self.assertEqual(before, sha256(path))
            bad_output = Path(tmp) / "bad.md"
            argv = [
                "emotion_sim.py", "--db", str(path), "--audio", tmp,
                "--full-library", "--only-no-a", "--best", "不A+不存在",
                "--out", str(bad_output),
            ]
            with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(2, emotion_sim.main())
            self.assertFalse(bad_output.exists())

    def test_sim_rejects_removed_or_incompatible_options(self):
        combinations = (
            ["emotion_sim.py", "--db", "x", "--audio", "y", "--markdown"],
            ["emotion_sim.py", "--db", "x", "--audio", "y", "--full-library"],
            [
                "emotion_sim.py", "--db", "x", "--audio", "y",
                "--only-no-a", "--best", "A7+B1+C",
            ],
        )
        for argv in combinations:
            with self.subTest(argv=argv):
                with mock.patch.object(sys, "argv", argv), contextlib.redirect_stderr(io.StringIO()):
                    with self.assertRaises(SystemExit) as raised:
                        emotion_sim.main()
                self.assertEqual(2, raised.exception.code)

    def test_empty_and_nonfinite_cache_arrays_are_explicit_failures(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "cache.db"
            create_music_db(path)
            insert_song(
                path,
                1,
                emotion_mirror.CURRENT_MODEL_VERSION,
                "artist",
                [0.2, 0.3, 0.4, 0.2, -0.2, -0.3, 0.1, 0.2],
            )
            cache = Path(tmp) / "cache.json"
            cache.write_text('{"1": []}', encoding="utf-8")
            argv = [
                "emotion_sim.py", "--db", str(path), "--audio", tmp,
                "--db-cache", str(cache),
            ]
            with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(1, emotion_sim.main())
            cache.write_text('{"1": [NaN]}', encoding="utf-8")
            with mock.patch.object(sys, "argv", argv), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(2, emotion_sim.main())


class FfmpegBoundaryTest(unittest.TestCase):
    def test_normal_timeout_output_limit_and_exit_reason(self):
        with tempfile.TemporaryDirectory() as tmp:
            fake = Path(tmp) / "fake_ffmpeg.py"

            def run(body):
                fake.write_text(
                    "#!/usr/bin/python3\n" + textwrap.dedent(body), encoding="utf-8"
                )
                fake.chmod(0o755)
                with mock.patch.object(emotion_sim, "FFMPEG", str(fake)):
                    return emotion_sim.decode_db("unused")

            result = run(
                "import struct, sys\n"
                "sys.stdout.buffer.write(struct.pack('<f', 0.5) * 80000)\n"
            )
            self.assertEqual(1, len(result))
            with mock.patch.object(emotion_sim, "MAX_FFMPEG_OUTPUT_BYTES", 32):
                with self.assertRaisesRegex(emotion_sim.DecodeError, "上限"):
                    run("import sys\nsys.stdout.buffer.write(b'x' * 100)\n")
            with mock.patch.object(emotion_sim, "FFMPEG_TIMEOUT_SEC", 0.05):
                with self.assertRaisesRegex(emotion_sim.DecodeError, "超时"):
                    run("import time\ntime.sleep(1)\n")
            with self.assertRaisesRegex(emotion_sim.DecodeError, "bad codec"):
                run("import sys\nsys.stderr.write('bad codec')\nsys.exit(3)\n")


if __name__ == "__main__":
    unittest.main(verbosity=2)
