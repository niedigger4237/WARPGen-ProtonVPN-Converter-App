#!/usr/bin/env bash
# From the WP Toolkit root on Linux. Uses the existing Gradle wrapper and JDK 17.
set -euo pipefail
root=$(pwd)
test -f android/gradlew
test -d desktop
export WG151_PROOF
WG151_PROOF="$(cd "$(dirname "$0")" && pwd)"
export WG151_RUN
WG151_RUN=$(mktemp -d)
printf 'Results in %s\n' "$WG151_RUN"
cat > "$WG151_RUN/proof.gradle" <<'GRADLE'
allprojects {
    afterEvaluate { project ->
        if (project.plugins.hasPlugin('org.jetbrains.kotlin.jvm')) {
            project.kotlin.sourceSets.test.kotlin.srcDir(System.getenv('WG151_PROOF') + '/worker')
            project.tasks.register('wg151Classpath') {
                dependsOn 'testClasses'
                doLast {
                    new File(System.getenv('WG151_RUN'), 'tests.path').text =
                        project.sourceSets.test.runtimeClasspath.asPath
                }
            }
        }
    }
}
GRADLE
bash android/gradlew -p desktop -I "$WG151_RUN/proof.gradle" wg151Classpath "$@"
cd "$root/desktop"
cp_test=$(cat "$WG151_RUN/tests.path")
python3 "$WG151_PROOF/reopen.py" java "$cp_test" | tee "$WG151_RUN/process.log"
out="$WG151_RUN/metrics.csv"
echo 'run,warm,cycles,calls,us,heapBefore,heapAfter,fdBefore,fdAfter,sealedBytes,live' > "$out"
for run in 1 2 3 4 5; do
    for n in 100 1000; do
        first=cold
        if ((run % 2 == 0)); then first=warm; fi
        log="$WG151_RUN/perf-$run-$n.log"
        WG151_FIRST="$first" WG151_CYCLES="$n" java -Xms48m -Xmx128m -XX:ActiveProcessorCount=2 \
            -cp "$cp_test" org.junit.runner.JUnitCore com.niefigger.wptoolkit.generator.warp.MasqueStrategyCacheTest \
            > "$log" || { tail -20 "$log"; exit 1; }
        sed -n "s/^.*WG151,/$run,/p" "$log" >> "$out"
    done
done
test "$(wc -l < "$out")" -eq 21
cat "$out"
