#!/usr/bin/env bash
# 单测结果的**可信判定**（防「假绿」，1.2.0 加入；1.7.1 补两个实测缺口）。
#
# ## 为什么需要这个脚本
#
# captain 在 1.2.0 收尾时踩到过一次：
#
# ```
# > Task :app:testDebugUnitTest FAILED
# java.io.EOFException
# Caused by: KryoException: Buffer underflow
#   at SerializableTestResult$Serializer.deserialize
#   at Test.getPreviousFailedTestClasses
# ```
#
# 这是 **Gradle 自己的测试结果缓存在读 `output-events.bin` 时崩了**，
# 而**测试一条都没有失败**。反过来也成立（更危险）：
#
# 实测确认 —— Gradle 在任务失败时会**先清空 `test-results/*.xml`**：
#
# ```
# $ ./gradlew testDebugUnitTest --tests com.cufiles.NO_SUCH_TEST_XYZ
# > Task :app:testDebugUnitTest FAILED
# $ ls test-results/testDebugUnitTest/*.xml | wc -l
# 0
# ```
#
# 于是任何写成「**sum(failures) == 0 ⇒ PASS**」的检查，在"一个测试都没跑"时
# 会得出 `failures=0` 并判成**通过** —— 这是**假绿**，比"假红"危险得多。
#
# ==========================================================================
# ## 1.7.1 补的两个缺口（都是实测出来的，不是推测）
# ==========================================================================
#
# ### 缺口 A（严重）：`FROM-CACHE` 假绿 —— checker 原本 PASS 且 exit=0
#
# 本工程 `gradle.properties` 里有 `org.gradle.caching=true`。于是：
#
# ```
# $ rm -rf app/build/test-results
# $ ./gradlew --offline --no-parallel :app:testDebugUnitTest      # 不带 --rerun-tasks
# > Task :app:testDebugUnitTest FROM-CACHE
# gradients exit=0
#
# $ ./tools/check-test-results.sh
#   测试类文件数 : 60   (下限 27)
#   测试条数     : 863   (下限 340)
#   failures : 0   errors : 0
# PASS: 60 个测试类 / 863 条测试，0 失败 0 错误。      ← 假绿！
# $ echo $?   → 0
# ```
#
# **一个用例都没执行**，但 60 个 XML 被 Gradle 从 build cache **复制回**来了。
# 三条判据（类数 / 条数 / failures）全过 —— 因为它们**共享同一个前提**
# （"XML 存在 ⟺ 刚跑过"），而 `org.gradle.caching=true` 打破了那个前提。
#
# ⚠️ 这不是"三道判据"，是**同一道判据的三个视角**。多数的遍数不解决问题。
#
# ### 缺口 B（永久性）：阈值写死 27 类 / 340 条（1.2.0 的数字）
#
# 真实基线早已是 60 类 / 863 条。**阈值过松不是"特定组合触发"，是每一次运行都在漏。**
# 逐级删类实测（1.7.1）：
#
# | 保留 | 实有类 / 条 | 旧 checker |
# |---|---|---|
# | 60 | 60 / 863 | PASS（正确） |
# | 40 | 40 / 656 | **PASS（错）** ← 已丢 20 个类 |
# | 34 | 34 / 603 | **PASS（错）** |
# | 30 | 30 / 528 | **PASS（错）** ← 已丢 30 个类 / 约 380 条 |
# | 28 | 28 / 484 | **PASS（错）** |
#
# 也就是说：**在这条脚本作为出包判据的全部时间里，它有约 44% 的用例不可见。**
#
# ## 本脚本的判据（**四条**同时成立才算 PASS；1.7.1 从三条加到四条）
#
# 1. **【新】本次运行必须"真的执行了测试"** —— 由 [Gradle 日志] 判定：
#    出现 `FROM-CACHE` / `UP-TO-DATE` / `NO-SOURCE` / `SKIPPED` 之一即 FAIL。
#    这是**唯一**能从根上挡住 `FROM-CACHE` 假绿的信号（见下方「为什么只能靠日志」）。
# 2. **XML 文件数 == 期望基线类数**（不再是宽松下限）。
# 3. **测试总数 == 期望基线条数**（不再是宽松下限）。
# 4. **failures + errors == 0**。
#
# ## 为什么"真的执行了"只能靠日志判，不能靠文件（三条候选都实测过）
#
# | 候选判据 | 实测结果 | 结论 |
# |---|---|---|
# | ② 看 `test-results/binary/` 的任务执行标记 | **真实跑** 与 **FROM-CACHE** 两种状态下 `binary/` 内容**逐字节同形**（都是 `output-events.bin`=0 + `results-generic.bin`=108806） | ❌ 不可用 |
# | ②′ 看 XML 的 mtime | 两种状态都是"刚刚"（FROM-CACHE 也把 XML 写出来，mtime 是新解压时刻） | ❌ 不可用 |
# | ① 看 Gradle 日志里的任务状态 | 真实跑：日志**零条** `FROM-CACHE`；假绿：`:app:testDebugUnitTest FROM-CACHE` 一条 | ✅ **唯一可靠的** |
#
# 所以本脚本采用 **①（日志作为显式输入）**，并把它做成**强制参数**：
# **不传日志就 FAIL**（不是"跳过这条判据"）。理由：
#
# - 若日志是**可选**的，调用方忘记传 ⇒ 这条判据静默失效 ⇒ 又回到假绿。
#   "忘传会失败"才是正确方向（与 `NavHostWiringGuardTest` 那条「静默跳过的守门测试
#   比没有更糟」同一口径）。
# - 不选"脚本自己跑 Gradle"（captain 提的 ③）：那会把本脚本从**查结果的脚本**变成
#   **跑测试的脚本**，职责变了，而且它就无法只针对"别人跑出来的结果"做审计
#   （比如 CI 里 gradle 与 checker 是两个 step）。
#
# 为了不让"必须传日志"变成使用负担，本脚本提供 `--run` 便捷模式：
# 它**帮你跑** `gradlew ... --rerun-tasks` 并把输出落到临时日志再判定。
# 这样"一键可信"与"职责分离"两条路都在，且**两条路都过同一套判据**。
#
# ## 期望基线从哪来（缺口 B 的修法）
#
# 优先级（高 → 低）：
# 1. **显式参数** `--min-classes N --min-tests N`；
# 2. **基线文件** `tools/test-baseline.txt`（`MIN_CLASSES=60` / `MIN_TESTS=863` 两行），
#    基线变更时**人工**更新（这就是 captain 要的"写在一个单独文件里"）；
# 3. 都没有 ⇒ FAIL（**不**回落到任何宽松默认值）。
#
# 判定用 **`!=`（相等）而不是 `<`（不低于）**：条数**变多**同样要人确认
# （新增用例是好事的，但出包判据必须跟着更新，否则下一个人会以为 863 是准的）。
# 差距会明确打印"少了 / 多了多少"，便于定位"是不是有人删了测试或被 `--tests` 过滤了"。
#
# ## 用法
#
# ```bash
# # ✅ 推荐：一键（脚本自己跑，自动带 --rerun-tasks，并强制校验真的执行）
# ./tools/check-test-results.sh --run
#
# # ✅ 职责分离：先跑并落盘日志，再把日志交给 checker
# ./gradlew --offline --no-parallel :app:testDebugUnitTest --rerun-tasks \
#     > /tmp/gradle-test.log 2>&1; echo "gradle exit=$?"
# ./tools/check-test-results.sh /tmp/gradle-test.log
#
# # 显式覆盖基线（例如某次只想跑一个子集自测）
# ./tools/check-test-results.sh /tmp/gradle-test.log --min-classes 60 --min-tests 863
# ```
#
# ⚠️ **退出码的坑**：不要把本脚本接管道再取 `$?`，那拿到的是 `tail` 的退出码：
# ```bash
# ./tools/check-test-results.sh ... | tail -5; echo "exit=$?"   # ❌ tail 的
# ./tools/check-test-results.sh ... > out.txt; echo "exit=$?"   # ✅ 脚本的
# ```
#
# 退出码：0 = PASS；1 = FAIL（假绿 / 数量与基线不符 / 真实失败）；2 = 结果目录缺失。

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
RESULTS_DIR="${RESULTS_DIR:-$REPO_ROOT/app/build/test-results/testDebugUnitTest}"
BASELINE_FILE="${BASELINE_FILE:-$SCRIPT_DIR/test-baseline.txt}"
GRADLE_LOG=""
MIN_CLASSES=""
MIN_TESTS=""
RUN_MODE=0

usage() {
    sed -n '/^# ## 用法/,/^# 退出码/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

# ---------------------------------------------------------------- 参数解析
while [ $# -gt 0 ]; do
    case "$1" in
        --run) RUN_MODE=1; shift ;;
        --min-classes) MIN_CLASSES="${2:-}"; shift 2 ;;
        --min-tests)   MIN_TESTS="${2:-}"; shift 2 ;;
        --baseline)    BASELINE_FILE="${2:-}"; shift 2 ;;
        --results)     RESULTS_DIR="${2:-}"; shift 2 ;;
        -h|--help)     usage; exit 0 ;;
        -*)            echo "未知选项：$1"; usage; exit 1 ;;
        JAVA21_HOME=*) JAVA21_HOME="${1#JAVA21_HOME=}"; shift ;;
        *)             GRADLE_LOG="$1"; shift ;;
    esac
done

# ---------------------------------------------------------------- JDK 校验
#
# ## 为什么必须有这一段（1.7.1 修订三，实测到的确定性假失败）
#
# 本工程依赖的 miuix AAR 是 **class file 65.0 = Java 21**（实测：
# `top/yukonga/miuix/kmp/blur/BlendColorEntry.class` 的 magic 后第 8 字节是 `0x41`）。
# 而本机 `java -version` 的**系统默认是 17**，`JAVA_HOME` 常常没设。
#
# 于是"裸跑 Gradle"会得到一批 `UnsupportedClassVersionError`：
#
# ```
# $ bash tools/check-test-results.sh --run          # 没设 JAVA_HOME
#   测试条数 : 858 (基线 864)   failures : 16
#   java.lang.UnsupportedClassVersionError: top/yukonga/miuix/kmp/blur/BlendColorEntry
#       has been compiled by a more recent version of the Java Runtime (class file version 65.0)
# ```
#
# **这是"确定性"的，不是并发抖动** —— 同一环境跑两次完全一样。
# 而且它极难看出来：判据 1/5（真执行）✅、判据 2/5（同源）✅、条数拦住了、
# 失败数拦住了 —— **四条判据都在如实报告"858 条 / 16 失败"，但真相是 JDK 不对**，
# 不是代码有 bug。
#
# ## 所以本段做两件事（captain 要的 ①+②）
#
# ① **自愈**：显式探测 JDK 21+（`JAVA21_HOME` > `JAVA_HOME` > 常见路径），找到就 export；
# ② **硬校验**：最终用的 JDK 若 < 21，**直接 FAIL 并给出正确命令** ——
#    **绝不静默用错的 JDK 跑出一堆假失败**（那正是又一种"看起来跑了、结果全错"）。
#
# 交付给下一个人：**不要**把这段删成"假设调用方已设好 JAVA_HOME"。
# 团队里所有命令都带 `export JAVA_HOME=...`，所以这个假设在文档里永远成立、
# 但在 `--run` 这种"一键"入口上**必然会被踩**。
JAVA_MIN_MAJOR="${JAVA_MIN_MAJOR:-21}"

# 取某个 java 可执行文件的主版本号（`17.0.21` → 17；`21.0.9` → 21）
java_major_of() {
    "$1" -version 2>&1 | head -1 | grep -oE '[0-9]+' | head -1
}

# 候选顺序：显式 JAVA21_HOME > 现有 JAVA_HOME > 本机常见路径 > PATH 上的 java
pick_java_home() {
    local cand
    for cand in "${JAVA21_HOME:-}" "${JAVA_HOME:-}" \
                /usr/lib/jvm/java-21-openjdk /usr/lib/jvm/java-21-openjdk-amd64 \
                /usr/lib/jvm/default-java; do
        [ -n "$cand" ] && [ -x "$cand/bin/java" ] || continue
        local maj; maj="$(java_major_of "$cand/bin/java")"
        if [ -n "$maj" ] && [ "$maj" -ge "$JAVA_MIN_MAJOR" ] 2>/dev/null; then
            echo "$cand"; return 0
        fi
    done
    return 1
}

CHOSEN_JAVA_HOME="$(pick_java_home || true)"
if [ -z "$CHOSEN_JAVA_HOME" ]; then
    echo "FAIL: 找不到 JDK ${JAVA_MIN_MAJOR}+。"
    echo
    echo "  **为什么必须 ${JAVA_MIN_MAJOR}+**：本工程依赖的 miuix AAR 是 class file 65.0"
    echo "  （= Java 21）。用更低的 JDK 跑，会得到一批"
    echo "  UnsupportedClassVersionError —— 那是**环境问题**，不是测试失败，"
    echo "  但它长得和测试失败一模一样（条数变少 + 若干 FAILED）。"
    echo
    echo "  当前状态："
    echo "    JAVA_HOME = ${JAVA_HOME:-<未设置>}"
    if command -v java >/dev/null 2>&1; then
        echo "    PATH java = $(java -version 2>&1 | head -1)"
    else
        echo "    PATH java = <没有 java>"
    fi
    echo
    echo "  修法（任选）："
    echo "    ① ./tools/check-test-results.sh --run JAVA21_HOME=/usr/lib/jvm/java-21-openjdk"
    echo "    ② JAVA21_HOME=/usr/lib/jvm/java-21-openjdk ./tools/check-test-results.sh --run"
    echo "    ③ export JAVA_HOME=/usr/lib/jvm/java-21-openjdk   # 与团队其它命令一致"
    exit 1
fi

export JAVA_HOME="$CHOSEN_JAVA_HOME"
echo "JDK：$JAVA_HOME（$(java_major_of "$JAVA_HOME/bin/java")）✅ 满足 class 65 / Java 21+ 要求"
echo

# ---------------------------------------------------------------- --run 模式
# 只有它会让本脚本去跑 Gradle；默认（传日志）保持"只查不跑"的职责。
if [ "$RUN_MODE" -eq 1 ]; then
    GRADLE_LOG="$(mktemp -t cufiles-gradle-XXXXXX.log)"
    echo "▶ 运行 Gradle 测试（强制 --rerun-tasks，防止 build cache 补回假结果）…"
    echo "  日志：$GRADLE_LOG"
    # ── 0.1.24：**必须持锁**，否则本脚本自己就成了并发源。
    #
    # 这不是洁癖：本脚本是本项目**唯一被批准的测试入口**，而它原来直接调
    # `./gradlew`。于是"按纪律跑测试"的人全都在违规，而且**看起来完全合规** ——
    # 它和别人的持锁构建并行时会互相清空 `test-results/`，症状是
    #   NoSuchFileException: .../binary/in-progress-results-generic.bin
    #   FAIL: 结果目录不存在（两种可能都不要当成 PASS）
    # 实测已发生过多次（`navigation-engineer` 02:50 那次就是这条路径）。
    #
    # 用 `flock` 只借"互斥"这一个语义，**不改** `$GRADLE_LOG` 的路径与判据 2
    # 的"日志与 XML 同源"比较（那两条依赖的是同一个文件）。
    (
        cd "$REPO_ROOT" || exit 1
        exec 9>"$REPO_ROOT/.gradle-build.lock"
        if ! flock -w 1200 9; then
            echo "❌ 等构建锁超过 20 分钟" >&2
            exit 124
        fi
        JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}" \
            ./gradlew --offline --no-parallel :app:testDebugUnitTest \
            --rerun-tasks --console=plain
    ) >"$GRADLE_LOG" 2>&1
    echo "  Gradle 退出码：$?（非 0 不必然是测试失败，见下方判据）"
    echo
fi

# ---------------------------------------------------------------- 判据 1：真的执行了
# 先判这一条：它一旦不过，后面所有 XML 统计都是**从缓存抄来的**，看了也没意义。
EXEC_VERDICT=0
if [ -z "$GRADLE_LOG" ]; then
    echo "FAIL: 没有提供 Gradle 日志。"
    echo
    echo "  为什么这是**硬性要求**：本工程开了 \`org.gradle.caching=true\`，删掉 XML 之后"
    echo "  不带 \`--rerun-tasks\` 跑，Gradle 会 \`FROM-CACHE\` 把旧 XML 复制回来 ——"
    echo "  于是「类数 / 条数 / failures」三条判据全过，而**一个用例都没执行**。"
    echo "  唯一能识别这种情况的信号在 Gradle 日志里，所以日志是必填的。"
    echo
    echo "  两种给法："
    echo "    ① ./tools/check-test-results.sh --run                 # 本脚本帮你跑（已带 --rerun-tasks）"
    echo "    ② ./gradlew --offline --no-parallel :app:testDebugUnitTest --rerun-tasks \\"
    echo "         > /tmp/gradle-test.log 2>&1"
    echo "       ./tools/check-test-results.sh /tmp/gradle-test.log"
    exit 1
fi

if [ ! -f "$GRADLE_LOG" ]; then
    echo "FAIL: 找不到 Gradle 日志文件：$GRADLE_LOG"
    exit 1
fi

# 只认**测试任务自己**的状态行，避免别的任务（例如 `compileDebugKotlin FROM-CACHE`）
# 把一次真实执行误判成假绿。
TEST_TASK_LINE="$(grep -E '^> Task :app:testDebugUnitTest\b' "$GRADLE_LOG" | tail -1)"

if [ -z "$TEST_TASK_LINE" ]; then
    echo "FAIL: Gradle 日志里找不到 \`> Task :app:testDebugUnitTest\` 这一行。"
    echo "      ⇒ 测试任务根本没跑（是不是只跑了 compile / 拼错了任务名？）"
    echo "      日志里的任务行："
    grep -E '^> Task ' "$GRADLE_LOG" | tail -5 | sed 's/^/        /'
    EXEC_VERDICT=1
elif echo "$TEST_TASK_LINE" | grep -qE 'FROM-CACHE'; then
    echo "FAIL: 测试任务是 \`FROM-CACHE\` —— **一个用例都没执行**，结果是从 build cache 复制回来的。"
    echo "      ⇒ 这正是「删了 test-results 但没带 --rerun-tasks」的假绿形态。"
    echo "      修法：跑的时候必须带 \`--rerun-tasks\`（或用 \`./tools/check-test-results.sh --run\`）。"
    EXEC_VERDICT=1
elif echo "$TEST_TASK_LINE" | grep -qE 'UP-TO-DATE|NO-SOURCE|SKIPPED'; then
    echo "FAIL: 测试任务是 \`$(echo "$TEST_TASK_LINE" | grep -oE 'UP-TO-DATE|NO-SOURCE|SKIPPED')\` —— 本次**没有执行**测试。"
    echo "      现有 XML 是**上一次**的结果，不能作为这次出包的依据。"
    echo "      修法：带 \`--rerun-tasks\` 重跑。"
    EXEC_VERDICT=1
fi

if [ "$EXEC_VERDICT" -ne 0 ]; then
    echo
    echo "（本条不通过时，后面的 XML 统计**不再展示** —— 结果不可信，看了只会误导。）"
    exit 1
fi

echo "判据 1/5 ✅ 测试任务真的执行了：$TEST_TASK_LINE"

# ---------------------------------------------------------------- 判据 1b：日志与 XML 同源
#
# ## 为什么必须有这一条（1.7.1 修订二，实测抓到的真 bug）
#
# 判据 1 只看日志、判据 2/3/4 只看 XML。**若这两者来自不同的运行，就组合出一个
# 谁都没见过的结论。** 实机复现（多人/多任务并行构建的常见情形）：
#
# ```
# 16:44:08  我跑 → 864 条 / 1 条失败（MotionTokensTest）
# 16:46:07  另一个构建跑 → 把 test-results/*.xml 整个覆盖成 863 条 / 0 失败
#
# $ bash tools/check-test-results.sh /tmp/rc2.log      # 拿的是 16:44 的日志
#   判据 1/4 ✅ 测试任务真的执行了：> Task :app:testDebugUnitTest FAILED   ← 日志说失败
#   测试条数 : 863   failures : 0                                        ← XML 说全绿
# PASS: 60 个测试类 / 863 条测试，0 失败 0 错误。   exit=0              ← ★ 假绿
# ```
#
# **日志自己都写着 `FAILED`，脚本却 PASS。** 这就是"判据各自成立、组合起来是错的"。
#
# 判据：**XML 的 mtime 不能晚于日志的 mtime**（XML 只能在对应那次运行里写出来）。
# 留一点余量（[MISMATCH_TOLERANCE_SEC]，默认 5s）覆盖文件系统时间戳粒度与
# "日志先 flush、XML 后落盘"的正常顺序。
MISMATCH_TOLERANCE_SEC="${MISMATCH_TOLERANCE_SEC:-5}"
XML_NEWEST="$(find "$RESULTS_DIR" -name '*.xml' -newer "$GRADLE_LOG" -print -quit 2>/dev/null || true)"

if [ -n "$XML_NEWEST" ]; then
    echo
    echo "FAIL: 结果 XML 比 Gradle 日志**更新** —— 两者不是同一次运行产生的。"
    echo "      日志：$GRADLE_LOG"
    echo "      比日志更新的 XML（例）：$XML_NEWEST"
    echo
    echo "  ⇒ 说明在你跑完之后，**有另一个构建覆盖了 $RESULTS_DIR**。"
    echo "     此时「日志说失败 / XML 说全绿」可以同时成立，组合出一个假结论。"
    echo "     处置：确认没有别的构建在跑（ps aux | grep -c '[G]radleDaemon'），"
    echo "           然后用 ./tools/check-test-results.sh --run 重跑一次（它自己跑自己查，天然同源）。"
    exit 1
fi

# ⚠️ 这里**刻意只做单向判定**（XML 不许比日志更新）。
#
# 反向（"日志比 XML 新太多"）**不做**：实测它会在**真实失败**的运行上误报 ——
# Gradle 在任务失败时会先清空/不重写 XML，于是"日志很新、XML 很旧"是
# **正常现象**（实测差 80s）。把它做成 FAIL 会把真失败误判成"工具问题"，
# 那比漏判更糟（会让人去重跑而不是去看失败原因）。
# 原始 bug（别的构建覆盖 XML）由**单向**判定已完全覆盖 —— 覆盖必然让 XML 变新。

echo "判据 2/5 ✅ 日志与结果 XML 来自同一次运行（XML 不晚于日志）"
echo

# ---------------------------------------------------------------- 判据 3/4：与基线比对
if [ -z "$MIN_CLASSES" ] || [ -z "$MIN_TESTS" ]; then
    if [ -f "$BASELINE_FILE" ]; then
        # shellcheck disable=SC1090
        . "$BASELINE_FILE"
        : "${MIN_CLASSES:=${BASELINE_CLASSES:-}}"
        : "${MIN_TESTS:=${BASELINE_TESTS:-}}"
    fi
fi

if [ -z "$MIN_CLASSES" ] || [ -z "$MIN_TESTS" ]; then
    echo "FAIL: 没有期望基线（类数 / 条数）。"
    echo
    echo "  旧版本这里回落到「27 类 / 340 条」（1.2.0 的数字），结果**丢 30 个类仍 PASS**。"
    echo "  现在**不再有宽松默认值**：基线必须明确给出。"
    echo
    echo "  给法（任选）："
    echo "    ① 确认基线文件存在且内容正确：$BASELINE_FILE"
    echo "         MIN_CLASSES=60"
    echo "         MIN_TESTS=863"
    echo "    ② 显式传：--min-classes 60 --min-tests 863"
    exit 1
fi

if [ ! -d "$RESULTS_DIR" ]; then
    echo "FAIL: 结果目录不存在：$RESULTS_DIR"
    echo
    echo "  两种可能，**都不要当成 PASS**："
    echo "  a) 测试任务根本没跑（用 \`--run\` 或带 --rerun-tasks 跑一下）；"
    echo "  b) 任务失败且 Gradle 把结果目录删了（实测：真实测试失败时目录会被删干净）。"
    exit 2
fi

# 用 python 解析，避免依赖 xmllint；只读 XML 头部的属性。
read -r FILES TESTS FAILURES ERRORS SKIPPED <<<"$(python3 - "$RESULTS_DIR" <<'PY'
import glob, re, sys
files = glob.glob(sys.argv[1] + "/*.xml")
tests = failures = errors = skipped = 0
for f in files:
    head = open(f, encoding="utf-8", errors="replace").read(4000)
    def attr(name):
        m = re.search(name + r'="(\d+)"', head)
        return int(m.group(1)) if m else 0
    tests += attr("tests")
    failures += attr("failures")
    errors += attr("errors")
    skipped += attr("skipped")
print(len(files), tests, failures, errors, skipped)
PY
)"

echo "结果目录：$RESULTS_DIR"
echo "  测试类文件数 : $FILES   (基线 $MIN_CLASSES)"
echo "  测试条数     : $TESTS   (基线 $MIN_TESTS)"
echo "  failures     : $FAILURES"
echo "  errors       : $ERRORS"
echo "  skipped      : $SKIPPED"
echo

STATUS=0

# ⚠️ 用 `!=` 而不是 `<`：**变多也要人确认**。否则新增用例后基线永远不会被更新，
# 而下一个人会以为旧的 863 是准的（这正是缺口 B 的成因）。
if [ "$FILES" -ne "$MIN_CLASSES" ]; then
    DIFF=$((FILES - MIN_CLASSES))
    if [ "$DIFF" -lt 0 ]; then
        echo "FAIL: 测试类数 $FILES 比基线 $MIN_CLASSES **少了 ${DIFF#-} 个**。"
        echo "      ⇒ 有人删了测试、或 --tests 把它过滤掉了、或任务中途失败导致部分类没跑。"
    else
        echo "FAIL: 测试类数 $FILES 比基线 $MIN_CLASSES **多了 $DIFF 个**。"
        echo "      ⇒ 新增了测试是好事，但**基线必须跟着更新**，否则下次少跑就没人发现。"
        echo "        确认后用：tools/test-baseline.txt 改 MIN_CLASSES=$FILES"
    fi
    STATUS=1
fi

if [ "$TESTS" -ne "$MIN_TESTS" ]; then
    DIFF=$((TESTS - MIN_TESTS))
    if [ "$DIFF" -lt 0 ]; then
        echo "FAIL: 测试条数 $TESTS 比基线 $MIN_TESTS **少了 ${DIFF#-} 条**。"
        echo "      ⇒ 可能是 --tests 过滤残留，或任务中途失败导致部分用例没跑。"
    else
        echo "FAIL: 测试条数 $TESTS 比基线 $MIN_TESTS **多了 $DIFF 条**。"
        echo "      ⇒ 确认后用：tools/test-baseline.txt 改 MIN_TESTS=$TESTS"
    fi
    STATUS=1
fi

if [ "$FAILURES" -ne 0 ] || [ "$ERRORS" -ne 0 ]; then
    echo "FAIL: 有 $FAILURES 条失败、$ERRORS 条错误。"
    STATUS=1
fi

if [ "$STATUS" -eq 0 ]; then
    echo "PASS: $FILES 个测试类 / $TESTS 条测试，0 失败 0 错误。"
    echo "      且判据 1 已确认本次**真的执行了**测试（不是 FROM-CACHE 补回的）。"
    echo "      判据 2 已确认结果 XML 与本次 Gradle 日志**同源**（没有被别的构建覆盖）。"
fi

exit "$STATUS"
