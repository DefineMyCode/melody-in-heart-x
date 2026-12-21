#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
情绪词表/锚点表的**单一真源镜像**。

直接解析 Kotlin 枚举、当前/v4/旧锚点表和规格清单，避免手抄漂移。
完整 modelVersion 使用精确 SQL 匹配；只给标签时使用转义后的 `label@%`
匹配。若生成物存在，则完整交叉校验所有规格常量。
"""
import hashlib
import io
import math
import os
import re
import sqlite3
import urllib.parse

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KOTLIN_SRC = os.path.join(
    ROOT, "core", "model", "src", "main", "java", "cn", "com", "dcsgo", "mihx",
    "core", "model", "EmotionGroup.kt",
)
SPEC_FILE = os.path.join(ROOT, "core", "model", "emotion_model_spec.properties")
GENERATED_KOTLIN = os.path.join(
    ROOT, "core", "model", "build", "generated", "emotionModelSpec", "kotlin",
    "cn", "com", "dcsgo", "mihx", "core", "model", "EmotionModelSpec.kt",
)

FINGERPRINT_SEPARATOR = "@"
FINGERPRINT_HEX_LENGTH = 32
_NUMERIC_SPEC_KEYS = (
    "dbFloor", "dbCeil", "vCalBias", "vCalScale",
    "vocalCompShift", "vocalCompThreshold",
)


def _read(path):
    with io.open(path, encoding="utf-8") as stream:
        return stream.read()


def _sha256(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def connect_readonly(db):
    """打开已存在数据库的只读连接；绝不创建、checkpoint 或写回原库。"""
    path = os.path.abspath(os.fspath(db))
    if not os.path.isfile(path):
        raise FileNotFoundError("找不到数据库: %s" % db)
    uri = "file:" + urllib.parse.quote(path, safe="/") + "?mode=ro"
    conn = sqlite3.connect(uri, uri=True)
    conn.execute("PRAGMA query_only = ON")
    return conn


# ── 规格清单 ────────────────────────────────────────────────────────────
def _parse_spec():
    props = {}
    for line in _read(SPEC_FILE).splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        key = key.strip()
        if key in props:
            raise RuntimeError("模型规格存在重复键: %s" % key)
        props[key] = value.strip()
    required = [
        "label", *_NUMERIC_SPEC_KEYS, "yamnetSha256", "headSha256",
    ]
    missing = [key for key in required if not props.get(key)]
    if missing:
        raise RuntimeError(
            "core/model/emotion_model_spec.properties 缺少必填项: %s" % ", ".join(missing)
        )
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", props["label"]):
        raise RuntimeError("模型 label 只能包含字母、数字、点、下划线和连字符")
    numbers = {}
    for key in _NUMERIC_SPEC_KEYS:
        try:
            numbers[key] = float(props[key])
        except ValueError as exc:
            raise RuntimeError("模型规格 %s 不是数值" % key) from exc
        if not math.isfinite(numbers[key]):
            raise RuntimeError("模型规格 %s 必须是有限数值" % key)
    if numbers["dbFloor"] >= numbers["dbCeil"]:
        raise RuntimeError("模型规格必须满足 dbFloor < dbCeil")
    if numbers["vCalScale"] <= 0.0:
        raise RuntimeError("模型规格必须满足 vCalScale > 0")
    if not 0.0 <= numbers["vocalCompThreshold"] <= 1.0:
        raise RuntimeError("模型规格必须满足 0 <= vocalCompThreshold <= 1")
    for key in ("yamnetSha256", "headSha256"):
        if not re.fullmatch(r"[0-9a-f]{64}", props[key]):
            raise RuntimeError("模型规格 %s 必须是 64 位小写 SHA-256" % key)
    return props


SPEC = _parse_spec()
CURRENT_LABEL = SPEC["label"]

# VocalCalibration 的 Python 镜像；数值只从当前规格清单读取，不在工具中另抄一份。
VOCAL_COMP_SHIFT = float(SPEC["vocalCompShift"])
VOCAL_COMP_THRESHOLD = float(SPEC["vocalCompThreshold"])


def shift_for(vocal_score):
    """与 VocalCalibration.shiftFor 一致：null 不补偿，阈值等值属于器乐组。"""
    if vocal_score is not None and vocal_score <= VOCAL_COMP_THRESHOLD:
        return VOCAL_COMP_SHIFT
    return 0.0


def adjusted_curve(curve, vocal_score):
    """只平移 valence；支持 pair 序列和 (n, 2) NumPy 数组。"""
    shift = shift_for(vocal_score)
    if shift == 0.0:
        return curve
    if isinstance(curve, (list, tuple)):
        return [(v + shift, a) for v, a in curve]
    adjusted = curve.copy()
    adjusted[:, 0] += shift
    return adjusted


# 与 Gradle 共用 128 位截断 SHA-256 身份。
_PARAMS_MATERIAL = "\n".join([
    SPEC["label"], SPEC["dbFloor"], SPEC["dbCeil"],
    SPEC["vCalBias"], SPEC["vCalScale"],
    SPEC["vocalCompShift"], SPEC["vocalCompThreshold"],
])
_FULL_MATERIAL = "\n".join([
    _PARAMS_MATERIAL, SPEC["yamnetSha256"], SPEC["headSha256"],
])
PARAMS_FINGERPRINT = _sha256(_PARAMS_MATERIAL)[:FINGERPRINT_HEX_LENGTH]
FINGERPRINT = _sha256(_FULL_MATERIAL)[:FINGERPRINT_HEX_LENGTH]
CURRENT_MODEL_VERSION = CURRENT_LABEL + FINGERPRINT_SEPARATOR + FINGERPRINT


# ── Kotlin 源解析 ───────────────────────────────────────────────────────
_ENTRY_RE = re.compile(
    r"^\s+([A-Z][A-Z0-9_]*)\(listOf\((?P<words>[^)]*)\),\s*"
    r"(?P<v>-?[0-9.]+)f,\s*(?P<a>-?[0-9.]+)f(?P<auto>, auto = (?:true|false))?\),"
)
_ANCHOR_RE = re.compile(
    r"^\s+([A-Z][A-Z0-9_]*) to \((?P<v>-?[0-9.]+)f to (?P<a>-?[0-9.]+)f\),"
)
_WORD_RE = re.compile(r'"([^"]+)"')


def _required_string_constant(src, name):
    match = re.search(r'const val %s\s*=\s*"([^"]+)"' % name, src)
    if not match:
        raise RuntimeError("Kotlin 源缺少字符串常量 %s" % name)
    return match.group(1)


def _parse_anchor_map(src, variable):
    anchors = {}
    in_block = False
    for line in src.splitlines():
        if variable in line and "Map<" in line:
            if in_block:
                raise RuntimeError("锚点表 %s 嵌套或重复" % variable)
            in_block = True
            continue
        if in_block:
            match = _ANCHOR_RE.match(line)
            if match:
                name = match.group(1)
                if name in anchors:
                    raise RuntimeError("锚点表 %s 存在重复组 %s" % (variable, name))
                anchors[name] = (float(match.group("v")), float(match.group("a")))
                continue
            if line.strip() == ")":
                in_block = False
    if in_block or not anchors:
        raise RuntimeError("未能完整解析锚点表 %s" % variable)
    return anchors


def _groups_with_anchors(groups, anchors, table_name):
    names = {group["name"] for group in groups}
    if set(anchors) != names:
        missing = sorted(names - set(anchors))
        extra = sorted(set(anchors) - names)
        raise RuntimeError(
            "%s 与枚举不完整对应，缺少=%s，多余=%s" % (table_name, missing, extra)
        )
    return [
        {
            "name": group["name"],
            "v": anchors[group["name"]][0],
            "a": anchors[group["name"]][1],
            "headline": group["headline"],
            "words": group["words"],
            "auto": group["auto"],
        }
        for group in groups
    ]


def _parse_kotlin():
    src = _read(KOTLIN_SRC)
    groups = []
    for line in src.splitlines():
        match = _ENTRY_RE.match(line)
        if not match:
            continue
        words = _WORD_RE.findall(match.group("words"))
        if not words:
            raise RuntimeError("情绪组 %s 没有词条" % match.group(1))
        auto_raw = match.group("auto")
        groups.append({
            "name": match.group(1),
            "v": float(match.group("v")),
            "a": float(match.group("a")),
            "headline": words[0],
            "words": words,
            "auto": not (auto_raw is not None and "false" in auto_raw),
        })
    names = [group["name"] for group in groups]
    if not groups or len(set(names)) != len(names):
        raise RuntimeError("情绪枚举为空或存在重复常量")
    if "const val CURRENT_MODEL_VERSION = EmotionModelSpec.MODEL_VERSION" not in src:
        raise RuntimeError("CURRENT_MODEL_VERSION 未引用 EmotionModelSpec.MODEL_VERSION")
    if "const val CURRENT_MODEL_LABEL = EmotionModelSpec.LABEL" not in src:
        raise RuntimeError("CURRENT_MODEL_LABEL 未引用 EmotionModelSpec.LABEL")
    calibrated = _required_string_constant(src, "ANCHORS_CALIBRATED_FOR")
    if calibrated != PARAMS_FINGERPRINT:
        raise RuntimeError("ANCHORS_CALIBRATED_FOR 与当前参数指纹不一致")
    legacy_label = _required_string_constant(src, "LEGACY_MODEL_LABEL")
    v4_label = _required_string_constant(src, "V4_MODEL_LABEL")
    v4_version = _required_string_constant(src, "V4_MODEL_VERSION")
    if not v4_version.startswith(v4_label + FINGERPRINT_SEPARATOR):
        raise RuntimeError("V4_MODEL_VERSION 与 V4_MODEL_LABEL 不一致")
    if "const val FINGERPRINT_SEPARATOR = '@'" not in src:
        raise RuntimeError("Kotlin 与 Python 的指纹分隔符不一致")
    legacy = _parse_anchor_map(src, "LEGACY_ANCHORS")
    v4 = _parse_anchor_map(src, "V4_ANCHORS")
    legacy_groups = _groups_with_anchors(groups, legacy, "LEGACY_ANCHORS")
    v4_groups = _groups_with_anchors(groups, v4, "V4_ANCHORS")
    return groups, legacy_groups, v4_groups, legacy_label, v4_label, v4_version


(
    _GROUPS_D,
    _LEGACY_GROUPS_D,
    _V4_GROUPS_D,
    LEGACY_LABEL,
    V4_LABEL,
    V4_MODEL_VERSION,
) = _parse_kotlin()

# 与 Kotlin 侧结构一致: (name, anchorV, anchorA, headline, auto)
GROUPS = [(g["name"], g["v"], g["a"], g["headline"], g["auto"]) for g in _GROUPS_D]
LEGACY_GROUPS = [
    (g["name"], g["v"], g["a"], g["headline"], g["auto"]) for g in _LEGACY_GROUPS_D
]
V4_GROUPS = [
    (g["name"], g["v"], g["a"], g["headline"], g["auto"]) for g in _V4_GROUPS_D
]
GROUPS_BY_NAME = {g["name"]: g for g in _GROUPS_D}
WORD_TO_GROUP = {}
for _group in _GROUPS_D:
    for _word in _group["words"]:
        if _word in WORD_TO_GROUP:
            raise RuntimeError("词条重复映射到多个枚举: %s" % _word)
        WORD_TO_GROUP[_word] = _group["name"]


def groups_for(model_version):
    """按完整标签的精确相等关系选择当前、v4 或旧锚点表。"""
    label = label_of(model_version)
    if label == CURRENT_LABEL:
        return GROUPS
    if label == V4_LABEL:
        return V4_GROUPS
    if label == LEGACY_LABEL:
        return LEGACY_GROUPS
    return LEGACY_GROUPS


def label_of(model_version):
    """版本串 → 坐标系标签('@' 之前)。"""
    return os.fspath(model_version).split(FINGERPRINT_SEPARATOR)[0]


def _escape_like(text):
    return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")


def label_pattern(model_version):
    """返回配合 `ESCAPE '\\'` 使用且带 @ 边界的标签匹配模式。"""
    label = label_of(model_version)
    if not label:
        raise ValueError("模型标签不能为空")
    return _escape_like(label) + "@%"


def model_version_filter(model_version, column="modelVersion"):
    """完整版本精确匹配；纯标签使用转义 LIKE，返回 SQL 片段和参数。"""
    if not re.fullmatch(r"(?:[A-Za-z_][A-Za-z0-9_]*\.)?[A-Za-z_][A-Za-z0-9_]*", column):
        raise ValueError("非法模型列名")
    if not model_version:
        raise ValueError("模型过滤条件不能为空")
    if FINGERPRINT_SEPARATOR in model_version:
        return "%s = ?" % column, (model_version,)
    return "%s LIKE ? ESCAPE '\\'" % column, (label_pattern(model_version),)


def _cross_check_generated():
    """若生成物存在，要求所有规格常量存在且值完整一致。"""
    if not os.path.isfile(GENERATED_KOTLIN):
        return
    src = _read(GENERATED_KOTLIN)
    for name, expected in (
        ("MODEL_VERSION", CURRENT_MODEL_VERSION),
        ("PARAMS_FINGERPRINT", PARAMS_FINGERPRINT),
        ("FINGERPRINT", FINGERPRINT),
        ("LABEL", CURRENT_LABEL),
    ):
        match = re.search(r'const val %s\s*=\s*"([^"]*)"' % name, src)
        if not match:
            raise RuntimeError("生成物缺少规格常量: %s" % name)
        if match.group(1) != expected:
            raise RuntimeError(
                "生成物与本模块不一致: %s 生成=%s 本模块=%s"
                % (name, match.group(1), expected)
            )
    for name, key in (
        ("DB_FLOOR", "dbFloor"),
        ("DB_CEIL", "dbCeil"),
        ("V_CAL_BIAS", "vCalBias"),
        ("V_CAL_SCALE", "vCalScale"),
        ("VOCAL_COMP_SHIFT", "vocalCompShift"),
        ("VOCAL_COMP_THRESHOLD", "vocalCompThreshold"),
    ):
        match = re.search(r"const val %s\s*=\s*([-+0-9.eE]+)f?" % name, src)
        if not match:
            raise RuntimeError("生成物缺少数值常量: %s" % name)
        actual = float(match.group(1))
        expected = float(SPEC[key])
        if not math.isclose(actual, expected, rel_tol=0.0, abs_tol=1e-12):
            raise RuntimeError(
                "生成物数值常量不一致: %s 生成=%s 本模块=%s" % (name, actual, expected)
            )


_cross_check_generated()

if __name__ == "__main__":
    print("current label   :", CURRENT_LABEL)
    print("current version :", CURRENT_MODEL_VERSION)
    print("params fingerprint:", PARAMS_FINGERPRINT)
    print("vocal shift     :", VOCAL_COMP_SHIFT)
    print("vocal threshold :", VOCAL_COMP_THRESHOLD)
    print("legacy label    :", LEGACY_LABEL)
    print("v4 label        :", V4_LABEL)
    print("groups          :", len(GROUPS))
    for group in GROUPS:
        print(
            "   %-8s (%+.3f, %+.3f)  %-4s auto=%s"
            % (group[0], group[1], group[2], group[3], group[4])
        )
