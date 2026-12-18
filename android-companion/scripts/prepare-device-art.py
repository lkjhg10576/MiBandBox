#!/usr/bin/env python3
"""从「小米运动健康」机型图包生成伴侣 App 的首页设备样式图与机型目录。

输入：解压后的 online_icons 目录（含 01_手表/、02_手环/ 两个子目录）。
输出：
  1. app/src/main/assets/device_art/<asset>.webp
     每台机型一张，取 big_preview（设备详情预览图，带表盘），
     按 alpha 裁剪后留 12px 透明边、等比缩到 TARGET_H 高。
  2. app/src/main/java/com/lkjhg/bandbox/core/device/DeviceArtData.kt
     设备名 / 别名目录（匹配逻辑在 DeviceArtCatalog.kt，不在这里生成）。

设备表是本文件里的 DEVICES，只有这里能加机型；改完重跑脚本即可，
不要手改生成的 Kotlin 或 assets（校验会拦住重复别名 / 缺图）。

用法：
  python3 scripts/prepare-device-art.py --source /path/to/online_icons

依赖 ImageMagick（convert）。
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import unicodedata

# ---------------------------------------------------------------------------
# 机型表（唯一真源）
#
# 字段：
#   id       资源名（assets/device_art/<id>.webp，同时作为匹配结果）
#   display  展示名（只用于生成目录注释 / 排查）
#   source   图包内文件名（big_preview 优先；缺失才用 big_icon）
#   aliases  匹配别名：中文全名、变体名、英文蓝牙名、型号代码都可写
#
# 说明：
# - 别名按「规范化后包含」匹配，最长者优先，所以变体（Pro / 陶瓷 / NFC /
#   42mm）天然压过基础名；同一基础名的多个变体不要互相包含，否则会误抢。
# - 图包里没有独立基础图的老机型（如 5/6/7/8 只有 NFC 版），把基础名
#   别名挂在唯一代表图上，保证「小米手环 8」也能匹配到对应外观。
# - 型号代码（o66cn 等）一并放进别名，SDK 偶尔会把型号写进设备名。
# ---------------------------------------------------------------------------

def band_en(num: str) -> list[str]:
    return [
        f"Xiaomi Smart Band {num}",
        f"Mi Smart Band {num}",
        f"Mi Band {num}",
        f"Smart Band {num}",
        f"Xiaomi Band {num}",
    ]


def redmi_band_en(num: str) -> list[str]:
    return [
        f"Redmi Smart Band {num}",
        f"Redmi Band {num}",
        f"REDMI Band {num}",
        f"REDMI Smart Band {num}",
    ]


def watch_en(name: str) -> list[str]:
    return [f"Xiaomi {name}", f"Mi {name}"]


DEVICES: list[dict] = [
    # ------------------------------------------------------------------ 手表
    dict(
        id="redmi_watch_5",
        display="REDMI Watch 5",
        source="REDMI_Watch_5_miwear.watch.o65_big_preview.webp",
        aliases=["REDMI Watch 5", "Redmi Watch 5", "红米手表 5", "红米手表5", "o65"],
    ),
    dict(
        id="redmi_watch_6",
        display="REDMI Watch 6",
        source="REDMI_Watch_6_miwear.watch.p65_big_preview.webp",
        aliases=["REDMI Watch 6", "Redmi Watch 6", "红米手表 6", "红米手表6", "p65"],
    ),
    dict(
        id="redmi_watch_6_active",
        display="REDMI Watch 6 活力版",
        source="REDMI_Watch_6_活力版_miwear.watch.q65acn_big_preview.webp",
        aliases=[
            "REDMI Watch 6 活力版",
            "Redmi Watch 6 活力版",
            "Redmi Watch 6 Active",
            "红米手表 6 活力版",
            "红米手表6活力版",
            "q65acn",
        ],
    ),
    dict(
        id="redmi_watch_3",
        display="Redmi Watch 3",
        source="Redmi_Watch_3_lchz.watch.m65s_big_preview.webp",
        aliases=["Redmi Watch 3", "REDMI Watch 3", "红米手表 3", "红米手表3", "m65s"],
    ),
    dict(
        id="redmi_watch_3_youth",
        display="Redmi Watch 3 青春版",
        source="Redmi_Watch_3_青春版_lchz.watch.m65ac_big_preview.webp",
        aliases=[
            "Redmi Watch 3 青春版",
            "REDMI Watch 3 青春版",
            "Redmi Watch 3 Youth",
            "Redmi Watch 3 Lite",
            "红米手表 3 青春版",
            "红米手表3青春版",
            "m65ac",
        ],
    ),
    dict(
        id="redmi_watch_4",
        display="Redmi Watch 4",
        source="Redmi_Watch_4_lchz.watch.n65_big_preview.webp",
        aliases=["Redmi Watch 4", "REDMI Watch 4", "红米手表 4", "红米手表4", "n65"],
    ),
    dict(
        id="redmi_watch_2",
        display="Redmi 手表 2",
        source="Redmi_手表_2_midr.watch.k65_big_preview.webp",
        aliases=["Redmi 手表 2", "Redmi Watch 2", "REDMI Watch 2", "红米手表 2", "红米手表2", "k65"],
    ),
    dict(
        id="redmi_watch_1",
        display="Redmi 手表",
        source="Redmi_手表_mijia.watch.v1_big_preview.webp",
        aliases=["Redmi 手表", "Redmi Watch", "REDMI Watch", "红米手表", "v1"],
    ),
    dict(
        id="xiaomi_watch_5_esim",
        display="Xiaomi Watch 5 eSIM",
        source="Xiaomi_Watch_5_eSIM_miwear.watch.o61lte_big_preview.webp",
        aliases=[
            "Xiaomi Watch 5 eSIM",
            "Mi Watch 5 eSIM",
            "小米手表 5 eSIM",
            "小米手表5 eSIM",
            "Xiaomi Watch 5",
            "小米手表5",
            "o61lte",
        ],
    ),
    dict(
        id="xiaomi_watch_6",
        display="Xiaomi Watch 6",
        source="Xiaomi_Watch_6_miwear.watch.q61_big_preview.webp",
        aliases=["Xiaomi Watch 6", "Mi Watch 6", "小米手表 6", "小米手表6", "q61"],
    ),
    dict(
        id="xiaomi_watch_color_2",
        display="Xiaomi Watch Color 2",
        source="Xiaomi_Watch_Color_2_midr.watch.k63_big_preview.webp",
        aliases=[
            "Xiaomi Watch Color 2",
            "Mi Watch Color 2",
            "小米手表 Color 2",
            "小米手表Color 2",
            "小米手表Color2",
            "k63",
        ],
    ),
    dict(
        id="xiaomi_watch_h1",
        display="Xiaomi Watch H1",
        source="Xiaomi_Watch_H1_mijia.watch.n60_big_preview.webp",
        aliases=["Xiaomi Watch H1", "Mi Watch H1", "小米手表 H1", "小米手表H1", "n60"],
    ),
    dict(
        id="xiaomi_watch_s1_pro",
        display="Xiaomi Watch S1 Pro",
        source="Xiaomi_Watch_S1_Pro_mijia.watch.l61_big_preview.webp",
        aliases=[
            "Xiaomi Watch S1 Pro",
            "Mi Watch S1 Pro",
            "小米手表 S1 Pro",
            "小米手表S1 Pro",
            "小米手表S1Pro",
            "l61",
        ],
    ),
    dict(
        id="xiaomi_watch_s1",
        display="Xiaomi Watch S1",
        source="Xiaomi_Watch_S1_midr.watch.k62_big_preview.webp",
        aliases=["Xiaomi Watch S1", "Mi Watch S1", "小米手表 S1", "小米手表S1", "k62"],
    ),
    dict(
        id="xiaomi_watch_s2_42",
        display="Xiaomi Watch S2 42mm",
        source="Xiaomi_Watch_S2_42mm_midr.watch.m62a_big_preview.webp",
        aliases=[
            "Xiaomi Watch S2 42mm",
            "Mi Watch S2 42mm",
            "Xiaomi Watch S2 42",
            "小米手表 S2 42mm",
            "小米手表S2 42mm",
            "小米手表S2 42",
            "m62a",
        ],
    ),
    dict(
        id="xiaomi_watch_s2_46",
        display="Xiaomi Watch S2 46mm",
        source="Xiaomi_Watch_S2_46mm_midr.watch.m62s_big_preview.webp",
        aliases=[
            "Xiaomi Watch S2 46mm",
            "Mi Watch S2 46mm",
            "Xiaomi Watch S2 46",
            "小米手表 S2 46mm",
            "小米手表S2 46mm",
            "小米手表S2 46",
            "m62s",
        ],
    ),
    dict(
        id="xiaomi_watch_s3_esim",
        display="Xiaomi Watch S3 eSIM（赛道版）",
        source="Xiaomi_Watch_S3_eSIM_mijia.watch.n62car_big_preview.webp",
        aliases=[
            "Xiaomi Watch S3 eSIM",
            "Mi Watch S3 eSIM",
            "Xiaomi Watch S3 eSIM 赛道版",
            "小米手表 S3 eSIM",
            "小米手表S3 eSIM",
            "小米手表S3eSIM 赛道版",
            "n62car",
        ],
    ),
    dict(
        id="xiaomi_watch_s3_esim_green",
        display="Xiaomi Watch S3 eSIM（橄榄绿）",
        source="Xiaomi_Watch_S3_eSIM_mijia.watch.n62cg_big_preview.webp",
        aliases=[
            "Xiaomi Watch S3 eSIM 橄榄绿",
            "Xiaomi Watch S3 eSIM Green",
            "小米手表 S3 eSIM 橄榄绿",
            "小米手表S3 eSIM 橄榄绿",
            "n62cg",
        ],
    ),
    dict(
        id="xiaomi_watch_s3",
        display="Xiaomi Watch S3",
        source="Xiaomi_Watch_S3_mijia.watch.n62_big_preview.webp",
        aliases=["Xiaomi Watch S3", "Mi Watch S3", "小米手表 S3", "小米手表S3", "n62"],
    ),
    dict(
        id="xiaomi_watch_s4_41",
        display="Xiaomi Watch S4 41mm",
        source="Xiaomi_Watch_S4_41mm_miwear.watch.o63_big_preview.webp",
        aliases=[
            "Xiaomi Watch S4 41mm",
            "Mi Watch S4 41mm",
            "Xiaomi Watch S4 41",
            "小米手表 S4 41mm",
            "小米手表S4 41mm",
            "小米手表S4 41",
            "Xiaomi Watch S4",
            "小米手表S4",
            "o63",
        ],
    ),
    dict(
        id="xiaomi_watch_s4_sport",
        display="Xiaomi Watch S4 Sport",
        source="Xiaomi_Watch_S4_Sport_mijia.watch.n62s_big_preview.webp",
        aliases=[
            "Xiaomi Watch S4 Sport",
            "Mi Watch S4 Sport",
            "小米手表 S4 Sport",
            "小米手表S4 Sport",
            "小米手表S4Sport",
            "n62s",
        ],
    ),
    dict(
        id="xiaomi_watch_s4_esim",
        display="Xiaomi Watch S4 eSIM（银色）",
        source="Xiaomi_Watch_S4_eSIM_mijia.watch.o62lte_big_preview.webp",
        aliases=[
            "Xiaomi Watch S4 eSIM",
            "Mi Watch S4 eSIM",
            "小米手表 S4 eSIM",
            "小米手表S4 eSIM",
            "o62lte",
        ],
    ),
    dict(
        id="xiaomi_watch_s4_esim_black",
        display="Xiaomi Watch S4 eSIM（黑色）",
        source="Xiaomi_Watch_S4_eSIM_mijia.watch.o62m_big_preview.webp",
        aliases=[
            "Xiaomi Watch S4 eSIM 黑色",
            "Xiaomi Watch S4 eSIM Black",
            "小米手表 S4 eSIM 黑色",
            "小米手表S4 eSIM 黑色",
            "o62m",
        ],
    ),
    dict(
        id="xiaomi_watch_s5_46",
        display="Xiaomi Watch S5 46mm",
        source="Xiaomi_Watch_S5_46mm_miwear.watch.p62_big_preview.webp",
        aliases=[
            "Xiaomi Watch S5 46mm",
            "Mi Watch S5 46mm",
            "Xiaomi Watch S5 46",
            "小米手表 S5 46mm",
            "小米手表S5 46mm",
            "小米手表S5 46",
            "p62",
        ],
    ),
    dict(
        id="xiaomi_watch_s5",
        display="Xiaomi Watch S5",
        source="Xiaomi_Watch_S5_miwear.watch.q63_big_preview.webp",
        aliases=["Xiaomi Watch S5", "Mi Watch S5", "小米手表 S5", "小米手表S5", "q63"],
    ),
    dict(
        id="mi_watch_color",
        display="小米手表 Color",
        source="小米手表Color_midr.watch.ds_big_preview.webp",
        aliases=["小米手表 Color", "小米手表Color", "Xiaomi Watch Color", "Mi Watch Color", "ds"],
    ),
    dict(
        id="mi_watch_color_sport",
        display="小米手表 Color 运动版",
        source="小米手表Color_运动版_midr.watch.sports_big_preview.webp",
        aliases=[
            "小米手表 Color 运动版",
            "小米手表Color 运动版",
            "小米手表Color运动版",
            "Xiaomi Watch Color Sport",
            "Xiaomi Watch Color Sports",
            "Mi Watch Color Sport",
            "sports",
        ],
    ),
    dict(
        id="mi_watch",
        display="小米手表",
        source="小米手表_xiaomi.watch.mars_big_icon.png",
        aliases=["小米手表", "Mi Watch", "Xiaomi Watch", "mars"],
    ),
    # ------------------------------------------------------------------ 手环
    dict(
        id="redmi_band_4",
        display="REDMI 手环 4",
        source="REDMI_手环_4_miwear.watch.q69cn_big_preview.webp",
        aliases=[
            "REDMI 手环 4",
            "Redmi 手环 4",
            "REDMI 手环4",
            "Redmi 手环4",
            "红米手环 4",
            "红米手环4",
            *redmi_band_en("4"),
            "q69cn",
        ],
    ),
    dict(
        id="redmi_band_2",
        display="Redmi 手环 2",
        source="Redmi_手环2_mijia.watch.m69_big_preview.webp",
        aliases=[
            "Redmi 手环 2",
            "Redmi 手环2",
            "红米手环 2",
            "红米手环2",
            *redmi_band_en("2"),
            "m69",
        ],
    ),
    dict(
        id="redmi_band_3",
        display="Redmi 手环 3",
        source="Redmi_手环3_miwear.watch.n69cn_big_preview.webp",
        aliases=[
            "Redmi 手环 3",
            "Redmi 手环3",
            "红米手环 3",
            "红米手环3",
            *redmi_band_en("3"),
            "n69cn",
        ],
    ),
    dict(
        id="redmi_band_1",
        display="Redmi 手环",
        source="Redmi_手环_mijia.watch.band01_big_preview.webp",
        aliases=["Redmi 手环", "红米手环", *redmi_band_en(""), "band01"],
    ),
    dict(
        id="mi_band_10_pro",
        display="小米手环 10 Pro",
        source="小米手环10_Pro_miwear.watch.p67cn_big_preview.webp",
        aliases=[
            "小米手环 10 Pro",
            "小米手环10 Pro",
            "小米手环10Pro",
            *band_en("10 Pro"),
            "p67cn",
        ],
    ),
    dict(
        id="mi_band_10_pro_ceramic",
        display="小米手环 10 Pro 陶瓷版",
        source="小米手环10_Pro_陶瓷版_miwear.watch.p67tc_big_preview.webp",
        aliases=[
            "小米手环 10 Pro 陶瓷版",
            "小米手环10 Pro 陶瓷版",
            "小米手环10Pro 陶瓷版",
            "小米手环10Pro陶瓷版",
            "小米手环10Pro陶瓷",
            "Xiaomi Smart Band 10 Pro Ceramic",
            "Mi Band 10 Pro Ceramic",
            "p67tc",
        ],
    ),
    dict(
        id="mi_band_10",
        display="小米手环 10",
        source="小米手环10_miwear.watch.o66cn_big_preview.webp",
        aliases=["小米手环 10", "小米手环10", *band_en("10"), "o66cn"],
    ),
    dict(
        id="mi_band_10_gold",
        display="小米手环 10 耀影金特别版",
        source="小米手环10_耀影金特别版_miwear.watch.o66lj_big_preview.webp",
        aliases=[
            "小米手环 10 耀影金特别版",
            "小米手环10 耀影金特别版",
            "小米手环10耀影金特别版",
            "小米手环10耀影金",
            "Xiaomi Smart Band 10 Gold",
            "Mi Band 10 Gold",
            "o66lj",
        ],
    ),
    dict(
        id="mi_band_10_ceramic",
        display="小米手环 10 陶瓷版",
        source="小米手环10_陶瓷版_miwear.watch.o66tc_big_preview.webp",
        aliases=[
            "小米手环 10 陶瓷版",
            "小米手环10 陶瓷版",
            "小米手环10陶瓷版",
            "小米手环10陶瓷",
            "Xiaomi Smart Band 10 Ceramic",
            "Mi Band 10 Ceramic",
            "o66tc",
        ],
    ),
    dict(
        id="mi_band_11_nfc",
        display="小米手环 11 NFC 版",
        source="小米手环11_NFC版_miwear.watch.q66nfc_big_preview.webp",
        aliases=[
            "小米手环 11 NFC 版",
            "小米手环11 NFC版",
            "小米手环11NFC版",
            "小米手环11NFC",
            "Xiaomi Smart Band 11 NFC",
            "Mi Band 11 NFC",
            # 图包没有无 NFC 的基础版 11，基础名落到这张（外观一致）。
            "小米手环 11",
            "小米手环11",
            *band_en("11"),
            "q66nfc",
        ],
    ),
    dict(
        id="mi_band_11_metal",
        display="小米手环 11 全金属版",
        source="小米手环11_全金属版_miwear.watch.q66u_big_preview.webp",
        aliases=[
            "小米手环 11 全金属版",
            "小米手环11 全金属版",
            "小米手环11全金属版",
            "小米手环11全金属",
            "Xiaomi Smart Band 11 Metal",
            "Mi Band 11 Metal",
            "q66u",
        ],
    ),
    dict(
        id="mi_band_11_genshin",
        display="小米手环 11 原神定制版",
        source="小米手环11_原神定制版_miwear.watch.q66ys_big_preview.webp",
        aliases=[
            "小米手环 11 原神定制版",
            "小米手环11 原神定制版",
            "小米手环11原神定制版",
            "小米手环11原神",
            "Xiaomi Smart Band 11 Genshin",
            "Mi Band 11 Genshin",
            "q66ys",
        ],
    ),
    dict(
        id="mi_band_11_ceramic",
        display="小米手环 11 陶瓷版",
        source="小米手环11_陶瓷版_miwear.watch.q66tc_big_preview.webp",
        aliases=[
            "小米手环 11 陶瓷版",
            "小米手环11 陶瓷版",
            "小米手环11陶瓷版",
            "小米手环11陶瓷",
            "Xiaomi Smart Band 11 Ceramic",
            "Mi Band 11 Ceramic",
            "q66tc",
        ],
    ),
    dict(
        id="mi_band_5_nfc",
        display="小米手环 5 NFC 版",
        source="小米手环5_NFC版_hmpace.bracelet.v5h_big_preview.webp",
        aliases=[
            "小米手环 5 NFC 版",
            "小米手环5 NFC版",
            "小米手环5NFC版",
            "小米手环5NFC",
            "Xiaomi Smart Band 5 NFC",
            "Mi Band 5 NFC",
            "小米手环 5",
            "小米手环5",
            *band_en("5"),
            "v5h",
        ],
    ),
    dict(
        id="mi_band_6_nfc",
        display="小米手环 6 NFC 版",
        source="小米手环6_NFC版_hmpace.motion.v6nfc_big_preview.webp",
        aliases=[
            "小米手环 6 NFC 版",
            "小米手环6 NFC版",
            "小米手环6NFC版",
            "小米手环6NFC",
            "Xiaomi Smart Band 6 NFC",
            "Mi Band 6 NFC",
            "小米手环 6",
            "小米手环6",
            *band_en("6"),
            "v6nfc",
        ],
    ),
    dict(
        id="mi_band_7_nfc",
        display="小米手环 7 NFC 版",
        source="小米手环7_NFC版_hmpace.watch.v7nfc_big_preview.webp",
        aliases=[
            "小米手环 7 NFC 版",
            "小米手环7 NFC版",
            "小米手环7NFC版",
            "小米手环7NFC",
            "Xiaomi Smart Band 7 NFC",
            "Mi Band 7 NFC",
            "小米手环 7",
            "小米手环7",
            *band_en("7"),
            "v7nfc",
        ],
    ),
    dict(
        id="mi_band_7_pro",
        display="小米手环 7 Pro",
        source="小米手环7_Pro_hqbd3.watch.l67_big_preview.webp",
        aliases=[
            "小米手环 7 Pro",
            "小米手环7 Pro",
            "小米手环7Pro",
            *band_en("7 Pro"),
            "l67",
        ],
    ),
    dict(
        id="mi_band_8_nfc",
        display="小米手环 8 NFC 版",
        source="小米手环8_NFC版_miwear.watch.m66nfc_big_preview.webp",
        aliases=[
            "小米手环 8 NFC 版",
            "小米手环8 NFC版",
            "小米手环8NFC版",
            "小米手环8NFC",
            "Xiaomi Smart Band 8 NFC",
            "Mi Band 8 NFC",
            "小米手环 8",
            "小米手环8",
            *band_en("8"),
            "m66nfc",
        ],
    ),
    dict(
        id="mi_band_8_pro",
        display="小米手环 8 Pro",
        source="小米手环8_Pro_lchz.watch.m67_big_preview.webp",
        aliases=[
            "小米手环 8 Pro",
            "小米手环8 Pro",
            "小米手环8Pro",
            *band_en("8 Pro"),
            "m67",
        ],
    ),
    dict(
        id="mi_band_8_pro_genshin",
        display="小米手环 8 Pro 原神定制版",
        source="小米手环8_Pro_原神定制版_lchz.watch.m67ys_big_preview.webp",
        aliases=[
            "小米手环 8 Pro 原神定制版",
            "小米手环8 Pro 原神定制版",
            "小米手环8Pro 原神定制版",
            "小米手环8Pro原神定制版",
            "小米手环8Pro原神",
            "Xiaomi Smart Band 8 Pro Genshin",
            "Mi Band 8 Pro Genshin",
            "m67ys",
        ],
    ),
    dict(
        id="mi_band_8_disney",
        display="小米手环 8 迪士尼 100 周年限定版",
        source="小米手环8_迪士尼100周年限定版_miwear.watch.m66dsn_big_preview.webp",
        aliases=[
            "小米手环 8 迪士尼 100 周年限定版",
            "小米手环8 迪士尼100周年限定版",
            "小米手环8迪士尼100周年限定版",
            "小米手环8迪士尼",
            "Xiaomi Smart Band 8 Disney",
            "Mi Band 8 Disney",
            "m66dsn",
        ],
    ),
    dict(
        id="mi_band_9_pro",
        display="小米手环 9 Pro",
        source="小米手环9_Pro_miwear.watch.n67cn_big_preview.webp",
        aliases=[
            "小米手环 9 Pro",
            "小米手环9 Pro",
            "小米手环9Pro",
            *band_en("9 Pro"),
            "n67cn",
        ],
    ),
    dict(
        id="mi_band_9",
        display="小米手环 9",
        source="小米手环9_miwear.watch.n66cn_big_preview.webp",
        aliases=["小米手环 9", "小米手环9", *band_en("9"), "n66cn"],
    ),
    dict(
        id="mi_band_9_ceramic",
        display="小米手环 9 陶瓷特别版",
        source="小米手环9_陶瓷特别版_miwear.watch.n66tc_big_preview.webp",
        aliases=[
            "小米手环 9 陶瓷特别版",
            "小米手环9 陶瓷特别版",
            "小米手环9陶瓷特别版",
            "小米手环9陶瓷",
            "Xiaomi Smart Band 9 Ceramic",
            "Mi Band 9 Ceramic",
            "n66tc",
        ],
    ),
]

# 首页 Hero 卡按 96×150dp 展示：450px 高正好是 xxhdpi（3×）下的显示尺寸。
# 原先 600px / quality=92 / alpha-quality=100 的 52 张图共 ~1.47 MB；450px + 80/75
# 约 0.59 MB，肉眼看不出差异，APK 体积与安装占用随之下降。
TARGET_H = 450
WEBP_QUALITY = "80"
WEBP_ALPHA_QUALITY = "75"
PUNCTUATION = set(
    " \t\r\n-_/\\.,:;·•()[]{}<>+&'\"`~|*#@!?、，。"
    "“”‘’《》【】（）…—–"
)


def normalize(text: str) -> str:
    text = unicodedata.normalize("NFKC", text).lower()
    text = text.replace("模拟", "").replace("mock", "")
    return "".join(ch for ch in text if not ch.isspace() and ch not in PUNCTUATION)


def find_source(root: str, name: str) -> str:
    for sub in ("01_手表", "02_手环"):
        path = os.path.join(root, sub, name)
        if os.path.isfile(path):
            return path
    raise SystemExit(f"图包里找不到 {name}")


def validate(devices: list[dict]) -> None:
    ids = set()
    owners: dict[str, str] = {}
    for dev in devices:
        if dev["id"] in ids:
            raise SystemExit(f"重复 id：{dev['id']}")
        ids.add(dev["id"])
        aliases = [normalize(a) for a in dev["aliases"]]
        if "" in aliases:
            raise SystemExit(f"{dev['id']} 有空白别名")
        for alias in aliases:
            prev = owners.get(alias)
            if prev is not None and prev != dev["id"]:
                raise SystemExit(f"别名冲突：{alias!r} 同时属于 {prev} 与 {dev['id']}")
            owners[alias] = dev["id"]


def kotlin_escape(text: str) -> str:
    return text.replace("\\", "\\\\").replace('"', '\\"')


def generate_catalog(devices: list[dict], out_path: str) -> None:
    lines = [
        "// Generated by scripts/prepare-device-art.py — do not edit by hand.",
        "package com.lkjhg.bandbox.core.device",
        "",
        "internal object DeviceArtData {",
        "    val arts: List<DeviceArtCatalog.Art> = listOf(",
    ]
    for dev in devices:
        lines.append("        DeviceArtCatalog.Art(")
        lines.append(f'            asset = "{kotlin_escape(dev["id"])}",')
        lines.append(f'            displayName = "{kotlin_escape(dev["display"])}",')
        lines.append("            aliases = listOf(")
        emitted: set[str] = set()
        for alias in dev["aliases"]:
            key = normalize(alias)
            if key in emitted:
                continue
            emitted.add(key)
            lines.append(f'                "{kotlin_escape(alias)}",')
        lines.append("            ),")
        lines.append("        ),")
    lines.append("    )")
    lines.append("}")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", required=True, help="解压后的 online_icons 目录")
    parser.add_argument(
        "--assets",
        default=os.path.join(
            os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
            "app/src/main/assets/device_art",
        ),
        help="device_art 输出目录",
    )
    parser.add_argument(
        "--catalog",
        default=os.path.join(
            os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
            "app/src/main/java/com/lkjhg/bandbox/core/device/DeviceArtData.kt",
        ),
        help="DeviceArtData.kt 输出路径",
    )
    args = parser.parse_args()

    root = os.path.abspath(args.source)
    if not os.path.isdir(root):
        raise SystemExit(f"图包目录不存在：{root}")
    validate(DEVICES)

    convert = shutil.which("magick") or shutil.which("convert")
    if not convert:
        raise SystemExit("需要 ImageMagick（magick / convert）")

    os.makedirs(args.assets, exist_ok=True)
    for dev in DEVICES:
        src = find_source(root, dev["source"])
        dst = os.path.join(args.assets, f"{dev['id']}.webp")
        cmd = [
            convert,
            src,
            "-trim",
            "+repage",
            "-bordercolor",
            "none",
            "-border",
            "12",
            "-filter",
            "Lanczos",
            "-resize",
            f"x{TARGET_H}",
            "-strip",
            "-define",
            "webp:method=6",
            "-define",
            f"webp:alpha-quality={WEBP_ALPHA_QUALITY}",
            "-quality",
            WEBP_QUALITY,
            dst,
        ]
        subprocess.run(cmd, check=True)
        print(f"{dev['id']:<28} <- {dev['source']}")

    generate_catalog(DEVICES, args.catalog)
    print(f"\n已生成 {len(DEVICES)} 张样式图 -> {args.assets}")
    print(f"已生成机型目录 -> {args.catalog}")
    expected = {f"{dev['id']}.webp" for dev in DEVICES}
    stale = sorted(
        name
        for name in os.listdir(args.assets)
        if name.endswith(".webp") and name not in expected
    )
    if stale:
        print("警告：assets 目录里有表外旧图（未自动删除）：" + "、".join(stale))


if __name__ == "__main__":
    main()