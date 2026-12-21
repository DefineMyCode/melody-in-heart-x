#!/usr/bin/env python3
"""Release APK metadata and certificate verification using only the stdlib."""
import argparse
import shlex
import subprocess
import sys

COMMAND_TIMEOUT_SEC = 60


def parse_badging(text, field):
    """Parse aapt2's package record with shell-style tokenization, not regexes."""
    if field not in ("versionName", "versionCode"):
        raise ValueError("不支持的 APK 字段: %s" % field)
    package_lines = [line for line in text.splitlines() if line.startswith("package: ")]
    if len(package_lines) != 1:
        raise ValueError("aapt2 badging 必须且只能包含一条 package 记录")
    values = {}
    for token in shlex.split(package_lines[0])[1:]:
        key, separator, value = token.partition("=")
        if separator:
            values[key] = value
    value = values.get(field, "")
    if not value:
        raise ValueError("最终 APK 缺少 %s" % field)
    if field == "versionCode" and (not value.isascii() or not value.isdigit()):
        raise ValueError("最终 APK versionCode 不是十进制整数: %s" % value)
    return value


def _sha256(value, description):
    normalized = value.strip().lower()
    try:
        raw = bytes.fromhex(normalized)
    except ValueError as exc:
        raise ValueError("%s 不是 SHA-256 十六进制摘要" % description) from exc
    if len(raw) != 32:
        raise ValueError("%s 必须是 64 位 SHA-256 十六进制摘要" % description)
    return normalized


def parse_certificate_digests(text):
    """Return every signer SHA-256 reported by apksigner."""
    marker = "certificate SHA-256 digest:"
    digests = []
    for line in text.splitlines():
        if marker in line:
            digest = line.rsplit(":", 1)[1]
            digests.append(_sha256(digest, "apksigner 证书摘要"))
    if not digests:
        raise ValueError("apksigner 输出没有证书 SHA-256 摘要")
    return digests


def _run(command):
    return subprocess.run(
        command,
        capture_output=True,
        text=True,
        timeout=COMMAND_TIMEOUT_SEC,
        check=False,
    )


def apk_field(args):
    result = _run([args.aapt2, "dump", "badging", args.apk])
    if result.returncode != 0:
        sys.stderr.write(result.stderr)
        return result.returncode or 1
    print(parse_badging(result.stdout, args.field))
    return 0


def certificate(args):
    expected = _sha256(args.expected_sha256, "预期证书")
    result = _run([args.apksigner, "verify", "--verbose", "--print-certs", args.apk])
    sys.stdout.write(result.stdout)
    sys.stderr.write(result.stderr)
    if result.returncode != 0:
        return result.returncode or 1
    actual = parse_certificate_digests(result.stdout)
    if any(digest != expected for digest in actual):
        raise ValueError(
            "APK 签名证书不匹配：预期 %s，实际 %s"
            % (expected, ",".join(actual))
        )
    print("APK certificate SHA-256 verified (%d signer(s))" % len(actual))
    return 0


def build_parser():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    field = commands.add_parser("apk-field")
    field.add_argument("--aapt2", required=True)
    field.add_argument("--apk", required=True)
    field.add_argument("--field", required=True, choices=("versionName", "versionCode"))
    field.set_defaults(handler=apk_field)
    cert = commands.add_parser("certificate")
    cert.add_argument("--apksigner", required=True)
    cert.add_argument("--apk", required=True)
    cert.add_argument("--expected-sha256", required=True)
    cert.set_defaults(handler=certificate)
    return parser


def main(argv=None):
    args = build_parser().parse_args(argv)
    try:
        return args.handler(args)
    except (ValueError, OSError, subprocess.TimeoutExpired) as exc:
        print("release verification failed: %s" % exc, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
