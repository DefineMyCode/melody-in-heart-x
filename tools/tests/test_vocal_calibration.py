#!/usr/bin/env python3
"""Python 工具与 Android v5 人声补偿、AAPT2 校验的轻量契约测试。"""
import math
from pathlib import Path
import sys
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

from emotion_mirror import (  # noqa: E402
    SPEC,
    VOCAL_COMP_SHIFT,
    VOCAL_COMP_THRESHOLD,
    adjusted_curve,
    shift_for,
)


class VocalCalibrationMirrorTest(unittest.TestCase):
    def test_constants_come_from_current_spec(self):
        self.assertEqual(0.091, VOCAL_COMP_SHIFT)
        self.assertEqual(0.010, VOCAL_COMP_THRESHOLD)
        self.assertEqual(float(SPEC["vocalCompShift"]), VOCAL_COMP_SHIFT)
        self.assertEqual(float(SPEC["vocalCompThreshold"]), VOCAL_COMP_THRESHOLD)

    def test_null_vocal_score_keeps_legacy_curve(self):
        curve = [(0.1, 0.4), (-0.3, -0.2)]
        self.assertEqual(0.0, shift_for(None))
        self.assertIs(curve, adjusted_curve(curve, None))
        self.assertEqual([(0.1, 0.4), (-0.3, -0.2)], curve)

    def test_threshold_is_inclusive(self):
        curve = [(-0.2, 0.3)]
        adjusted = adjusted_curve(curve, VOCAL_COMP_THRESHOLD)
        self.assertEqual(VOCAL_COMP_SHIFT, shift_for(VOCAL_COMP_THRESHOLD))
        self.assertAlmostEqual(-0.2 + VOCAL_COMP_SHIFT, adjusted[0][0])
        self.assertEqual(0.3, adjusted[0][1])

    def test_instrumental_curve_shifts_only_valence_once(self):
        curve = [(0.1, 0.4), (-0.3, -0.2)]
        adjusted = adjusted_curve(curve, 0.0)
        self.assertEqual([(0.1, 0.4), (-0.3, -0.2)], curve)
        for original, compensated in zip(curve, adjusted):
            self.assertAlmostEqual(original[0] + VOCAL_COMP_SHIFT, compensated[0])
            self.assertEqual(original[1], compensated[1])

    def test_vocal_curve_is_not_compensated(self):
        curve = [(0.1, 0.4), (-0.3, -0.2)]
        above_threshold = math.nextafter(VOCAL_COMP_THRESHOLD, math.inf)
        self.assertEqual(0.0, shift_for(above_threshold))
        self.assertEqual(0.0, shift_for(1.0))
        self.assertIs(curve, adjusted_curve(curve, 1.0))
        self.assertEqual(curve, adjusted_curve(curve, above_threshold))


class Aapt2VerificationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = ET.parse(ROOT / "gradle" / "verification-metadata.xml").getroot()
        cls.ns = {"v": "https://schema.gradle.org/dependency-verification"}

    def test_no_global_aapt2_jar_trust(self):
        path = "./v:configuration/v:trusted-artifacts/v:trust"
        trusts = self.root.findall(path, self.ns)
        exempted = [
            node.attrib.get("file", "")
            for node in trusts
            if "aapt2" in node.attrib.get("file", "").lower()
        ]
        self.assertEqual([], exempted)

    def test_listed_aapt2_artifacts_keep_specific_sha256(self):
        components = self.root.findall(
            "./v:components/v:component[@group='com.android.tools.build'][@name='aapt2']",
            self.ns,
        )
        self.assertTrue(components)
        artifacts = [
            artifact
            for component in components
            for artifact in component.findall("v:artifact", self.ns)
        ]
        self.assertTrue(any("linux.jar" in a.attrib["name"] for a in artifacts))
        for artifact in artifacts:
            with self.subTest(artifact=artifact.attrib["name"]):
                digest = artifact.find("v:sha256", self.ns)
                self.assertIsNotNone(digest)
                self.assertRegex(digest.attrib["value"], r"^[0-9a-f]{64}$")


if __name__ == "__main__":
    unittest.main(verbosity=2)
