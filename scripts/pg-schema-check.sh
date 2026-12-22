#!/usr/bin/env bash
#
# pg-schema-check.sh — SuperSonic PostgreSQL schema 对齐校验
#
# 以 db/schema-postgres.sql 为权威定义，对比目标 PostgreSQL 库（information_schema /
# pg_catalog）的表、列与索引/唯一约束，输出差异清单和 ALTER / CREATE / DROP 建议。
# 典型用途：存量库升级前检查漂移，例如：
#   - s2_domain 缺 description 列              -> 建议 ADD COLUMN
#   - s2_chat_parse 带错误唯一约束 commonindex -> 建议 DROP CONSTRAINT + CREATE INDEX
# 修复 SQL 与 launchers/standalone/src/main/resources/config.update/sql-update-postgres.sql 一致，
# 修复后重跑本脚本应报无差异。
#
# 用法:
#   pg-schema-check.sh [--schema FILE] [--host H] [--port P] [--dbname DB]
#                      [--username U] [--password P] [--psql PATH]
#
#   连接参数缺省时使用 libpq 环境变量（PGHOST / PGPORT / PGDATABASE / PGUSER / PGPASSWORD，
#   或 ~/.pgpass）。对比范围是连接的 current_schema（默认 public）。
#   权威 schema 缺省时从脚本位置向上查找 launchers/standalone/src/main/resources/db/schema-postgres.sql；
#   发行包内使用时请用 --schema 指定（可先用 unzip 从 supersonic_standalone.jar 解出该文件）。
#
# 退出码: 0 无差异; 1 发现差异或警告; 2 用法 / 环境 / 连接错误。

set -u

PROGNAME=$(basename "$0")

usage() {
  sed -n '2,29p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
}

die() {
  echo "[$PROGNAME] 错误: $*" >&2
  exit 2
}

# ---------------- 参数解析 ----------------
SCHEMA_FILE="${SCHEMA_FILE:-}"
PSC_HOST="${PGHOST:-}"
PSC_PORT="${PGPORT:-}"
PSC_DB="${PGDATABASE:-}"
PSC_USER="${PGUSER:-}"
PSC_PASSWORD="${PGPASSWORD:-}"
PSQL_BIN="${PSQL:-psql}"

while [ $# -gt 0 ]; do
  case "$1" in
    --schema)   [ $# -ge 2 ] || usage; SCHEMA_FILE="$2"; shift 2 ;;
    --host)     [ $# -ge 2 ] || usage; PSC_HOST="$2"; shift 2 ;;
    --port)     [ $# -ge 2 ] || usage; PSC_PORT="$2"; shift 2 ;;
    --dbname)   [ $# -ge 2 ] || usage; PSC_DB="$2"; shift 2 ;;
    --username) [ $# -ge 2 ] || usage; PSC_USER="$2"; shift 2 ;;
    --password) [ $# -ge 2 ] || usage; PSC_PASSWORD="$2"; shift 2 ;;
    --psql)     [ $# -ge 2 ] || usage; PSQL_BIN="$2"; shift 2 ;;
    -h|--help)  usage ;;
    *)          usage ;;
  esac
done

# ---------------- 权威 schema 定位 ----------------
find_schema() {
  local dir="$1" i
  for i in 1 2 3 4 5 6; do
    if [ -f "$dir/launchers/standalone/src/main/resources/db/schema-postgres.sql" ]; then
      echo "$dir/launchers/standalone/src/main/resources/db/schema-postgres.sql"
      return 0
    fi
    dir="$dir/.."
  done
  return 1
}

if [ -z "$SCHEMA_FILE" ]; then
  SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd -P)
  SCHEMA_FILE=$(find_schema "$SCRIPT_DIR") || SCHEMA_FILE=""
  [ -n "$SCHEMA_FILE" ] || die "未找到权威 schema 文件，请用 --schema 指定 schema-postgres.sql"
fi
[ -f "$SCHEMA_FILE" ] || die "权威 schema 文件不存在: $SCHEMA_FILE"

# ---------------- psql 可用性 ----------------
command -v "$PSQL_BIN" >/dev/null 2>&1 || die "找不到 psql: $PSQL_BIN（可用 --psql 指定路径）"

psql_db() {
  local sql="$1"
  local args=(-X -q -A -t -F "$(printf '\t')" -v ON_ERROR_STOP=1)
  [ -n "$PSC_HOST" ] && args+=( -h "$PSC_HOST" )
  [ -n "$PSC_PORT" ] && args+=( -p "$PSC_PORT" )
  [ -n "$PSC_USER" ] && args+=( -U "$PSC_USER" )
  [ -n "$PSC_DB" ]   && args+=( -d "$PSC_DB" )
  PGPASSWORD="$PSC_PASSWORD" "$PSQL_BIN" "${args[@]}" -c "$sql"
}

LIVE_SCHEMA=$(psql_db "SELECT current_schema();") || die "连接目标库失败（检查连接参数 / .pgpass）"
LIVE_SCHEMA=$(echo "$LIVE_SCHEMA" | head -1 | tr -d '[:space:]')
CONN_DESC="${PSC_USER:-当前用户}@${PSC_HOST:-本地socket}:${PSC_PORT:-5432}/${PSC_DB:-默认库} schema=$LIVE_SCHEMA"

# ---------------- 解析权威 schema（POSIX awk） ----------------
WORK_DIR=$(mktemp -d "${TMPDIR:-/tmp}/pg-schema-check.XXXXXX") || die "无法创建临时目录"
trap 'rm -rf "$WORK_DIR"' EXIT

# 词表 TSV：
#   TABLE\t表
#   COLUMN\t表\t列\t原始定义(去逗号)\t类型token
#   UQCON\t表\t约束名(匿名记"-")\t列清单
#   INDEX\t表\t索引名\t0|1(是否UNIQUE)\t列清单
awk '
function trim(s){ sub(/^[ \t]+/, "", s); sub(/[ \t]+$/, "", s); return s }
function cutpfx(line, low, pfx) {
  if (index(low, pfx) != 1) return "\x01"
  return substr(line, length(pfx) + 1)
}
function is_kw(w) {
  return (w=="constraint"||w=="primary"||w=="unique"||w=="foreign"||w=="check"||w=="exclude"||w=="key"||w=="index")
}
BEGIN { intable = 0; tbl = "" }
{
  line = $0
  sub(/[ \t]+$/, "", line)
  if (line ~ /^[ \t]*--/ || trim(line) == "") next
  low = tolower(line)

  if (!intable && index(low, "create table if not exists") == 1) {
    rest = cutpfx(line, low, "create table if not exists")
    split(trim(rest), a, /[ \t]+/)
    tbl = tolower(a[1])
    print "TABLE\t" tbl
    intable = 1
    next
  }
  if (!intable && index(low, "create index") == 1) {
    isuniq = 0
    r = cutpfx(line, low, "create ")
    if (index(tolower(r), "unique ") == 1) {
      isuniq = 1
      r = cutpfx(r, tolower(r), "unique ")
    }
    r = cutpfx(r, tolower(r), "index ")
    if (index(tolower(r), "if not exists ") == 1) r = cutpfx(r, tolower(r), "if not exists ")
    r = trim(r); low2 = tolower(r)
    split(r, b, /[ \t]+/)
    iname = tolower(b[1])
    p = index(low2, " on ")
    rest2 = trim(substr(r, p + 4))
    split(rest2, c, /[ \t]+/)
    itbl = tolower(c[1])
    s = index(r, "(")
    match(low2, /\)[ \t]*;?[ \t]*$/)
    cols = trim(substr(r, s + 1, RSTART - s - 1))
    print "INDEX\t" itbl "\t" iname "\t" isuniq "\t" cols
    next
  }

  if (intable) {
    if (low ~ /^[ \t]*\);?[ \t]*$/) { intable = 0; next }
    first = low
    sub(/^[ \t]+/, "", first)
    sub(/[ \t(].*$/, "", first)
    raw = trim(line)
    sub(/,[ \t]*$/, "", raw)
    if (first == "constraint") {
      split(raw, cc, /[ \t]+/)
      cname = tolower(cc[2])
      if (index(low, "unique") > 0) {
        rlow = tolower(raw)
        s = index(raw, "(")
        match(rlow, /\)[ \t]*$/)
        ucols = trim(substr(raw, s + 1, RSTART - s - 1))
        print "UQCON\t" tbl "\t" cname "\t" ucols
      }
      next
    }
    if (first == "unique") {          # 表级匿名 UNIQUE (cols)，PG 自动生成约束名
      s = index(raw, "(")
      match(tolower(raw), /\)[ \t]*$/)
      ucols = trim(substr(raw, s + 1, RSTART - s - 1))
      print "UQCON\t" tbl "\t-\t" ucols
      next
    }
    if (is_kw(first)) next
    split(raw, t, /[ \t]+/)
    print "COLUMN\t" tbl "\t" first "\t" raw "\t" tolower(t[2])
  }
}
' "$SCHEMA_FILE" > "$WORK_DIR/authority.tsv"

[ -s "$WORK_DIR/authority.tsv" ] || die "权威 schema 解析结果为空，请确认文件格式: $SCHEMA_FILE"

# ---------------- 采集线上库实际定义 ----------------
psql_db "SELECT tablename FROM pg_tables WHERE schemaname = current_schema();" \
  > "$WORK_DIR/live_tables.tsv" || die "查询 pg_tables 失败"

psql_db "SELECT table_name, column_name, data_type FROM information_schema.columns
         WHERE table_schema = current_schema() ORDER BY 1, 2;" \
  > "$WORK_DIR/live_columns.tsv" || die "查询 information_schema.columns 失败"

psql_db "SELECT r.relname, c.conname, pg_get_constraintdef(c.oid)
         FROM pg_constraint c
         JOIN pg_class r ON r.oid = c.conrelid
         JOIN pg_namespace n ON n.oid = r.relnamespace
         WHERE c.contype = 'u' AND n.nspname = current_schema();" \
  > "$WORK_DIR/live_uqcons.tsv" || die "查询 pg_constraint 失败"

# 索引（排除主键/唯一约束的底层索引；PG 中约束名与底层索引同名），第4列为列清单（规范化用）
psql_db "SELECT i.tablename, i.indexname,
                CASE WHEN i.indexdef LIKE 'CREATE UNIQUE%' THEN 1 ELSE 0 END,
                regexp_replace(i.indexdef, '^.*\(', '')
         FROM pg_indexes i
         WHERE i.schemaname = current_schema()
           AND i.indexname NOT IN (
             SELECT c.conname FROM pg_constraint c
             JOIN pg_class r ON r.oid = c.conrelid
             JOIN pg_namespace n ON n.oid = r.relnamespace
             WHERE n.nspname = current_schema() AND c.contype IN ('p','u'));" \
  > "$WORK_DIR/live_indexes.tsv" || die "查询 pg_indexes 失败"

sort -u "$WORK_DIR/live_tables.tsv"  -o "$WORK_DIR/live_tables.tsv"
sort -u "$WORK_DIR/live_columns.tsv" -o "$WORK_DIR/live_columns.tsv"
sort -u "$WORK_DIR/live_uqcons.tsv"  -o "$WORK_DIR/live_uqcons.tsv"
sort -u "$WORK_DIR/live_indexes.tsv" -o "$WORK_DIR/live_indexes.tsv"

# ---- 规范化（列清单比较键：小写、去空白） ----
norm_cols() { echo "$1" | tr -d '[:space:]' | tr '[:upper:]' '[:lower:]'; }

awk -F '\t' '$1=="TABLE"{print $2}'                   "$WORK_DIR/authority.tsv" | sort -u > "$WORK_DIR/auth_tables.txt"
awk -F '\t' '$1=="COLUMN"{print $2"\t"$3}'            "$WORK_DIR/authority.tsv" | sort -u > "$WORK_DIR/auth_columns.tsv"
awk -F '\t' '$1=="INDEX"{print $2"\t"$3"\t"$4"\t"$5}' "$WORK_DIR/authority.tsv" | sort -u > "$WORK_DIR/auth_indexes.tsv"

# 权威唯一约束：具名 / 匿名（按列清单匹配）
awk -F '\t' '$1=="UQCON" && $3!="-" {print $2"\t"$3}' "$WORK_DIR/authority.tsv" | sort -u > "$WORK_DIR/auth_uqcons_named.txt"
awk -F '\t' '$1=="UQCON" && $3=="-" {k=$4; gsub(/[ \t]/,"",k); print $2"\t"tolower(k)}' \
  "$WORK_DIR/authority.tsv" | sort -u > "$WORK_DIR/auth_uqcols_unnamed.txt"

# 线上唯一约束：table\tname 及 table\tname\tcolskey
awk -F '\t' '{print $1"\t"$2}' "$WORK_DIR/live_uqcons.tsv" | sort -u > "$WORK_DIR/live_uqcons.txt"
awk -F '\t' '{d=$3; sub(/^[^=]*\([ \t]*/,"",d); sub(/\)[ \t]*$/,"",d); gsub(/[ \t]/,"",d); print $1"\t"$2"\t"tolower(d)}' \
  "$WORK_DIR/live_uqcons.tsv" > "$WORK_DIR/live_uqcols.tsv"

# 线上索引：table\tname 及 table\tname\tuniq\tcolskey
awk -F '\t' '{print $1"\t"$2}' "$WORK_DIR/live_indexes.tsv" | sort -u > "$WORK_DIR/live_indexes.txt"
awk -F '\t' '{k=$4; sub(/\)[ \t]*$/,"",k); gsub(/[ \t]/,"",k); print $1"\t"$2"\t"$3"\t"tolower(k)}' \
  "$WORK_DIR/live_indexes.tsv" > "$WORK_DIR/live_idxkeys.tsv"

cut -f1 "$WORK_DIR/live_tables.tsv"   | sort -u > "$WORK_DIR/live_tables.txt"
cut -f1,2 "$WORK_DIR/live_columns.tsv" | sort -u > "$WORK_DIR/live_columns.txt"

# 同名索引已由「多余唯一约束」条目给出建索引建议的，记录在此避免重复上报
: > "$WORK_DIR/covered_idx.txt"

# ---------------- 差异与建议 ----------------
: > "$WORK_DIR/report.txt"
DIFF_COUNT=0
WARN_COUNT=0

emit_diff() {
  DIFF_COUNT=$((DIFF_COUNT + 1))
  printf '%s\n' "$1" >> "$WORK_DIR/report.txt"
}
emit_warn() {
  WARN_COUNT=$((WARN_COUNT + 1))
  printf '%s\n' "$1" >> "$WORK_DIR/report.txt"
}

# 1) 缺表
awk 'NR==FNR { live[$1]=1; next } { if (!($1 in live)) print $1 }' \
  "$WORK_DIR/live_tables.txt" "$WORK_DIR/auth_tables.txt" > "$WORK_DIR/missing_tables.txt"

if [ -s "$WORK_DIR/missing_tables.txt" ]; then
  while IFS= read -r t; do
    emit_diff "[差异·缺表] $t —— 权威 schema 中有此表，目标库没有；请对照 schema-postgres.sql 执行对应 CREATE TABLE IF NOT EXISTS $t (...)。"
  done < "$WORK_DIR/missing_tables.txt"
fi

# 2) 缺失列（仅统计线上已存在的表；建议 SQL 使用权威文件里的原始定义）
awk -F '\t' 'NR==FNR { if ($0 != "") live_tables[$1]=1; next }
             { if ($1 in live_tables) print $1 "\t" $2 }' \
  "$WORK_DIR/live_tables.txt" "$WORK_DIR/auth_columns.tsv" > "$WORK_DIR/auth_cols_oktbl.tsv"

awk -F '\t' 'NR==FNR { live[$1 "\t" $2]=1; next }
             { if (!($1 "\t" $2 in live)) print $1 "\t" $2 }' \
  "$WORK_DIR/live_columns.txt" "$WORK_DIR/auth_cols_oktbl.tsv" > "$WORK_DIR/missing_columns.txt"

if [ -s "$WORK_DIR/missing_columns.txt" ]; then
  while IFS="$(printf '\t')" read -r tbl col; do
    def=$(awk -F '\t' -v t="$tbl" -v c="$col" '$1=="COLUMN" && $2==t && $3==c {print $4; exit}' "$WORK_DIR/authority.tsv")
    emit_diff "[差异·缺列] $tbl.$col —— 新代码依赖此列（缺失时查询报 column \"...\" does not exist）
    ALTER TABLE $tbl ADD COLUMN IF NOT EXISTS $def;"
  done < "$WORK_DIR/missing_columns.txt"
fi

# 3) 类型差异（警告级；类型规范化后对比，串长度不比对）
awk -F '\t' '
function normtype(t) {
  t = tolower(t)
  if (t ~ /^varchar/ || t ~ /^character varying/) return "character varying"
  if (t == "serial")    return "integer"
  if (t == "bigserial") return "bigint"
  if (t == "int" || t == "integer" || t == "int4") return "integer"
  if (t == "bigint" || t == "int8") return "bigint"
  if (t == "smallint" || t == "int2") return "smallint"
  if (t == "timestamp") return "timestamp without time zone"
  if (t == "timestamptz") return "timestamp with time zone"
  if (t == "bool")      return "boolean"
  if (t == "double")    return "double precision"
  return t
}
NR==FNR { if (NF >= 3) live[$1 "\t" $2] = $3; next }
$1 == "COLUMN" {
  key = $2 "\t" $3
  if (key in live && normtype($5) != live[key])
    print "[警告·类型] " $2 "." $3 " 权威=" normtype($5) " 实际=" live[key] " —— 请人工核对，必要时:\n    ALTER TABLE " $2 " ALTER COLUMN " $3 " TYPE " $5 ";"
}' "$WORK_DIR/live_columns.tsv" "$WORK_DIR/authority.tsv" > "$WORK_DIR/type_warn.txt"

if [ -s "$WORK_DIR/type_warn.txt" ]; then
  while IFS= read -r line; do emit_warn "$line"; done < "$WORK_DIR/type_warn.txt"
fi

# 4) 线上多出的唯一约束：具名对具名比较；匿名（权威记 "-"）按列清单匹配视为一致
comm -23 "$WORK_DIR/live_uqcons.txt" "$WORK_DIR/auth_uqcons_named.txt" > "$WORK_DIR/cand_extra_uqcons.txt"

awk -F '\t' 'NR==FNR { ck[$1 "\t" $2]=$3; next }
             { print $0 "\t" ck[$1 "\t" $2] }' \
  "$WORK_DIR/live_uqcols.tsv" "$WORK_DIR/cand_extra_uqcons.txt" > "$WORK_DIR/cand_extra_with_cols.tsv"

awk -F '\t' 'NR==FNR { unnamed[$1 "\t" $2]=1; next }
             { if (!($1 "\t" $3 in unnamed)) print $1 "\t" $2 "\t" $3 }' \
  "$WORK_DIR/auth_uqcols_unnamed.txt" "$WORK_DIR/cand_extra_with_cols.tsv" > "$WORK_DIR/extra_uqcons.txt"

if [ -s "$WORK_DIR/extra_uqcons.txt" ]; then
  while IFS="$(printf '\t')" read -r tbl cname colskey; do
    cdef=$(awk -F '\t' -v t="$tbl" -v n="$cname" '$1==t && $2==n {print $3; exit}' "$WORK_DIR/live_uqcons.tsv")
    aidx=$(awk -F '\t' -v t="$tbl" -v n="$cname" '$1==t && $2==n {print $3 "\t" $4; exit}' "$WORK_DIR/auth_indexes.tsv")
    if [ -n "$aidx" ]; then
      auniq=$(echo "$aidx" | cut -f1)
      acols=$(echo "$aidx" | cut -f2)
      kw="UNIQUE"; [ "$auniq" = "0" ] && kw=""
      emit_diff "[差异·唯一约束漂移] $tbl.$cname ($cdef) —— 权威 schema 在此列上定义的是$([ "$auniq" = "1" ] && echo 唯一 || echo 普通)索引而非唯一约束；唯一约束会阻断多行写入（如 s2_chat_parse 多候选解析 duplicate key）
    ALTER TABLE $tbl DROP CONSTRAINT IF EXISTS $cname;
    CREATE INDEX IF NOT EXISTS $cname ON $tbl ($acols);"
      printf '%s\t%s\n' "$tbl" "$cname" >> "$WORK_DIR/covered_idx.txt"
    else
      emit_diff "[差异·多余唯一约束] $tbl.$cname ($cdef) —— 权威 schema 无此唯一约束；会阻断多行写入
    ALTER TABLE $tbl DROP CONSTRAINT IF EXISTS $cname;"
    fi
  done < "$WORK_DIR/extra_uqcons.txt"
fi

# 4b) 权威唯一约束在线上缺失（具名对具名；匿名按列清单，唯一索引也可承载）
awk -F '\t' 'NR==FNR { live_tables[$1]=1; next }
             { if ($1 in live_tables) print $0 }' \
  "$WORK_DIR/live_tables.txt" "$WORK_DIR/auth_uqcons_named.txt" > "$WORK_DIR/auth_uqnamed_oktbl.txt"
comm -23 "$WORK_DIR/auth_uqnamed_oktbl.txt" "$WORK_DIR/live_uqcons.txt" > "$WORK_DIR/missing_uqnamed.txt"

# 匿名唯一约束：权威列组合未在线上唯一约束/唯一索引的列组合中出现则视为缺失
awk -F '\t' '{print $1 "\t" $3}' "$WORK_DIR/live_uqcols.tsv" > "$WORK_DIR/live_uq_cover.txt"
awk -F '\t' '$3 == "1" { k=$4; sub(/\)[ \t]*$/,"",k); gsub(/[ \t]/,"",k); print $1 "\t" tolower(k) }' \
  "$WORK_DIR/live_idxkeys.tsv" >> "$WORK_DIR/live_uq_cover.txt"
sort -u "$WORK_DIR/live_uq_cover.txt" -o "$WORK_DIR/live_uq_cover.txt"

awk -F '\t' 'NR==FNR { cover[$1 "\t" $2]=1; next }
             { if (!($1 "\t" $2 in cover)) print $1 "\t" $2 }' \
  "$WORK_DIR/live_uq_cover.txt" "$WORK_DIR/auth_uqcols_unnamed.txt" > "$WORK_DIR/missing_uqunnamed.txt"

if [ -s "$WORK_DIR/missing_uqnamed.txt" ]; then
  while IFS="$(printf '\t')" read -r tbl cname; do
    ucols=$(awk -F '\t' -v t="$tbl" -v n="$cname" '$1=="UQCON" && $2==t && $3==n {print $4; exit}' "$WORK_DIR/authority.tsv")
    emit_diff "[差异·缺唯一约束] $tbl.$cname —— 权威 schema 要求唯一约束 ($ucols)
    ALTER TABLE $tbl ADD CONSTRAINT $cname UNIQUE ($ucols);"
  done < "$WORK_DIR/missing_uqnamed.txt"
fi

if [ -s "$WORK_DIR/missing_uqunnamed.txt" ]; then
  while IFS="$(printf '\t')" read -r tbl colskey; do
    ucols=$(awk -F '\t' -v t="$tbl" -v k="$colskey" '$1=="UQCON" && $2=="-" && $3==t { c=$4; gsub(/[ \t]/,"",c); if (tolower(c)==k) {print $4; exit} }' "$WORK_DIR/authority.tsv")
    emit_diff "[差异·缺唯一约束] $tbl ($colskey) —— 权威 schema 要求此列组合唯一
    ALTER TABLE $tbl ADD CONSTRAINT uk_${tbl}_unq UNIQUE ($ucols);"
  done < "$WORK_DIR/missing_uqunnamed.txt"
fi

# 5) 权威索引缺失（仅统计线上已存在的表；已覆盖的跳过）
awk -F '\t' 'NR==FNR { if ($0 != "") live_tables[$1]=1; next }
             { if ($1 in live_tables) print $0 }' \
  "$WORK_DIR/live_tables.txt" "$WORK_DIR/auth_indexes.tsv" > "$WORK_DIR/auth_idx_oktbl.tsv"

awk -F '\t' 'NR==FNR { live[$1 "\t" $2]=1; next }
             { if (!($1 "\t" $2 in live)) print $0 }' \
  "$WORK_DIR/live_indexes.txt" "$WORK_DIR/auth_idx_oktbl.tsv" > "$WORK_DIR/missing_indexes.tsv"

if [ -s "$WORK_DIR/covered_idx.txt" ]; then
  awk -F '\t' 'NR==FNR { covered[$1 "\t" $2]=1; next }
               { if (!($1 "\t" $2 in covered)) print $0 }' \
    "$WORK_DIR/covered_idx.txt" "$WORK_DIR/missing_indexes.tsv" > "$WORK_DIR/missing_indexes.tsv.new"
  mv "$WORK_DIR/missing_indexes.tsv.new" "$WORK_DIR/missing_indexes.tsv"
fi

if [ -s "$WORK_DIR/missing_indexes.tsv" ]; then
  while IFS="$(printf '\t')" read -r tbl iname auniq cols; do
    kw="UNIQUE"; [ "$auniq" = "0" ] && kw=""
    emit_diff "[差异·缺索引] $tbl.$iname —— 权威 schema 要求此索引（${kw} ${cols}）
    CREATE INDEX IF NOT EXISTS $iname ON $tbl ($cols);"
  done < "$WORK_DIR/missing_indexes.tsv"
fi

# 6) 同名索引唯一性与权威不一致（线上索引 vs 权威索引）
awk -F '\t' 'NR==FNR { u[$1 "\t" $2]=$3; next }
             { key = $1 "\t" $2
               if (key in u && u[key] != $3) print $0 "\t" u[key] }' \
  "$WORK_DIR/auth_indexes.tsv" "$WORK_DIR/live_idxkeys.tsv" > "$WORK_DIR/uniq_mismatch.tsv"

if [ -s "$WORK_DIR/uniq_mismatch.tsv" ]; then
  while IFS="$(printf '\t')" read -r tbl iname luniq colskey auniq; do
    cols=$(awk -F '\t' -v t="$tbl" -v n="$iname" '$1==t && $2==n {print $5; exit}' "$WORK_DIR/authority.tsv")
    emit_diff "[差异·索引唯一性不一致] $tbl.$iname —— 权威要求 $([ "$auniq" = "1" ] && echo UNIQUE || echo 普通) 索引，线上是 $([ "$luniq" = "1" ] && echo UNIQUE || echo 普通) 索引
    DROP INDEX IF EXISTS $iname;
    CREATE INDEX IF NOT EXISTS $iname ON $tbl ($cols);"
  done < "$WORK_DIR/uniq_mismatch.tsv"
fi

# 7) 线上多出的唯一索引（非约束承载且列组合与权威任何唯一定义都不对应）
awk -F '\t' '$3 == "1" { print $1 "\t" $2 "\t" $4 }' "$WORK_DIR/live_idxkeys.tsv" > "$WORK_DIR/live_uqidx.txt"

awk -F '\t' 'NR==FNR { k=$2; gsub(/[ \t]/,"",k); authk[$1 "\t" tolower(k)]=1; next }
             { if (!($1 "\t" $3 in authk)) print $1 "\t" $2 "\t" $3 }' \
  "$WORK_DIR/auth_indexes.tsv" "$WORK_DIR/live_uqidx.txt" > "$WORK_DIR/extra_uqidx_step1.txt"

awk -F '\t' 'NR==FNR { unnamed[$1 "\t" $2]=1; next }
             { if (!($1 "\t" $3 in unnamed)) print $1 "\t" $2 }' \
  "$WORK_DIR/auth_uqcols_unnamed.txt" "$WORK_DIR/extra_uqidx_step1.txt" > "$WORK_DIR/extra_uqidx.txt"

if [ -s "$WORK_DIR/extra_uqidx.txt" ]; then
  while IFS="$(printf '\t')" read -r tbl iname; do
    emit_diff "[差异·多余唯一索引] $tbl.$iname —— 权威 schema 无此唯一索引；会阻断多行写入
    DROP INDEX IF EXISTS $iname;"
  done < "$WORK_DIR/extra_uqidx.txt"
fi

# 8) 线上多出的列 / 普通索引 / 表 —— 仅提示，不给破坏性 SQL
awk -F '\t' 'NR==FNR { a[$1 "\t" $2]=1; next }
             { if (!($1 "\t" $2 in a)) print $1 "." $2 }' \
  "$WORK_DIR/auth_columns.tsv" "$WORK_DIR/live_columns.txt" > "$WORK_DIR/extra_columns.txt"

if [ -s "$WORK_DIR/extra_columns.txt" ]; then
  while IFS= read -r c; do emit_warn "[警告·多余列] $c —— 线上有而权威 schema 没有，请人工确认来源"; done < "$WORK_DIR/extra_columns.txt"
fi

awk -F '\t' 'NR==FNR { a[$1 "\t" $2]=1; next }
             $3 == "0" { if (!($1 "\t" $2 in a)) print $1 "." $2 }' \
  "$WORK_DIR/auth_indexes.tsv" "$WORK_DIR/live_idxkeys.tsv" > "$WORK_DIR/extra_indexes.txt"

if [ -s "$WORK_DIR/extra_indexes.txt" ]; then
  while IFS= read -r ix; do emit_warn "[警告·多余索引] $ix —— 线上有而权威 schema 没有（通常无害，人工确认即可）"; done < "$WORK_DIR/extra_indexes.txt"
fi

awk 'NR==FNR { auth[$1]=1; next } { if (!($1 in auth)) print $1 }' \
  "$WORK_DIR/auth_tables.txt" "$WORK_DIR/live_tables.txt" > "$WORK_DIR/extra_tables.txt"

if [ -s "$WORK_DIR/extra_tables.txt" ]; then
  while IFS= read -r t; do emit_warn "[警告·多余表] $t —— 线上有而权威 schema 没有，请人工确认来源"; done < "$WORK_DIR/extra_tables.txt"
fi

# ---------------- 输出 ----------------
echo "=================================================================="
echo " SuperSonic PG schema 校验"
echo " 权威 schema : $SCHEMA_FILE"
echo " 目标库      : $CONN_DESC"
echo "=================================================================="

if [ -s "$WORK_DIR/report.txt" ]; then
  cat "$WORK_DIR/report.txt"
  echo "------------------------------------------------------------------"
  echo "汇总: 发现 $DIFF_COUNT 处差异、$WARN_COUNT 处警告。"
  echo "请按上面建议修复（存量库迁移参见 launchers/standalone/src/main/resources/config.update/sql-update-postgres.sql），修复后重跑本脚本应报无差异。"
  exit 1
else
  echo "无差异: 目标库的表 / 列 / 索引与 schema-postgres.sql 一致。"
  exit 0
fi
