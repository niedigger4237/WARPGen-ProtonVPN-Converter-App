"""Run on Linux with a Kotlin/JVM classpath containing ProcessCacheKt and Toolkit Desktop."""
import base64
import os
import subprocess
import sys
import tempfile
from contextlib import ExitStack
from pathlib import Path

key = base64.b64encode(os.urandom(32)).decode() + "\n"
java, cp = sys.argv[1:]
worker = "com.niefigger.wptoolkit.generator.warp.ProcessCacheKt"
with tempfile.TemporaryDirectory() as directory:
    cmd = [java, "-Xmx64m", "-XX:ActiveProcessorCount=1", "-cp", cp, worker, directory]
    for phase, expected in (("race", 1), ("parallel", 4)):
        with ExitStack() as stack:
            jobs = []
            for i in range(1, 5):
                job = stack.enter_context(subprocess.Popen(
                    cmd + [str(i), phase], text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE))
                job.stdin.write(key)
                job.stdin.flush()
                jobs.append(job)
            for job in jobs:
                assert job.stdout.readline().strip() == "ready"
            for job in jobs:
                job.stdin.write("start\n")
                job.stdin.close()
            results = [job.stdout.read().strip() for job in jobs]
            assert all(job.wait(timeout=20) == 0 for job in jobs)
            assert results.count("saved=true") == expected and results.count("saved=false") == 4 - expected
            print(phase, expected, "of 4 writes committed", flush=True)
    subprocess.run(cmd + ["0", "verify"], input=key, text=True, check=True, timeout=20)
    assert not list(Path(directory).glob("*.tmp"))
    print("temporary files=0")
