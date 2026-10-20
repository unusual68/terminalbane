#!/usr/bin/env bash
# 【修626-CS43】安全部署：解决"导出同名文件不覆盖（Android MediaStore 去重）⇒ 看起来部署了、其实没生效"。
#
# 用法：bash tools/deploy-file.sh <本地文件> <设备绝对路径>
#   ① 用**唯一文件名**（带时间戳）导出到 Download/DSHA/
#   ② 回读导出副本的 md5，与本地比对（不一致 = 导出没成功，直接失败）
#   ③ cp 到目标路径，再回读目标文件 md5 比对
#   任一步不符即 exit 1 并打印原因。
set -u
LOCAL="$1"
TARGET="$2"
[ -f "$LOCAL" ] || { echo "❌ 本地文件不存在：$LOCAL"; exit 1; }
case "$TARGET" in
  /storage/emulated/0/*) : ;;
  *) echo "❌ 目标必须是设备路径（/storage/emulated/0/...）：$TARGET"; exit 1 ;;
esac

BASE=$(basename "$LOCAL")
UNIQ="${BASE}.$(date +%s%N)"
STAGE_DIR="/storage/emulated/0/Download/DSHA"
LOCAL_MD5=$(md5sum "$LOCAL" | awk '{print $1}')

echo "== 部署 $BASE → $TARGET（唯一名 $UNIQ）"
/root/dsh-bin/adb-shell "rm -f $STAGE_DIR/$UNIQ" >/dev/null 2>&1
cp -f "$LOCAL" "out/$UNIQ"
RESP=$(curl -s -m 90 -G -H @/root/.dsh/.bridge_headers "http://127.0.0.1:3090/app/export" \
        --data-urlencode "path=$(pwd)/out/$UNIQ")
echo "   导出：$RESP"
[ -f "$STAGE_DIR/$UNIQ" ] || { echo "❌ 导出文件未出现：$STAGE_DIR/$UNIQ（媒体库没落盘）"; exit 1; }
STAGE_MD5=$(md5sum "$STAGE_DIR/$UNIQ" | awk '{print $1}')
[ "$STAGE_MD5" = "$LOCAL_MD5" ] || { echo "❌ 导出副本与本地不一致：$STAGE_MD5 != $LOCAL_MD5"; exit 1; }

/root/dsh-bin/adb-shell "cp $STAGE_DIR/$UNIQ $TARGET" >/dev/null 2>&1
# 注意：adt-shell 会在 stdout 末尾多打一行 [EXIT=n]，必须只取第一行的 md5
TARGET_MD5=$(/root/dsh-bin/adb-shell "md5sum $TARGET" 2>/dev/null | grep -oE '^[0-9a-f]{32}' | head -1)
[ "$TARGET_MD5" = "$LOCAL_MD5" ] || { echo "❌ 目标文件 md5 不符：$TARGET_MD5 != $LOCAL_MD5"; exit 1; }
echo "✅ 已部署并核验：$TARGET（md5 $LOCAL_MD5）"
echo "   （回滚点请自行先 cp 目标为 .preXXX 备份；本脚本不修改任何现有文件）"
