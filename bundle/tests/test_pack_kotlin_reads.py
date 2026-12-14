"""Cross-language check (plan Task 35): the Kotlin readers accept the pack the Python pipeline builds. Builds the
fixture pack with the CLI (stub tiles), signs it with a runtime key, serves it over HTTP, packs it with
tools/make-pnpack.sh, then runs PipelineFixtureTest in :core with -PfixturePack=<dir> and checks its JUnit report."""
import functools
import http.server
import json
import shutil
import subprocess
import threading
import xml.etree.ElementTree as ET
from pathlib import Path

import pytest

from packfixtures import build_fixture_pack, sign_with_runtime_key

REPO = Path(__file__).resolve().parents[2]
ANDROID = REPO / "android"
REPORT = ANDROID / "core/build/test-results/test/TEST-org.privatenav.core.pack.PipelineFixtureTest.xml"


@pytest.fixture
def pnpack_dir(tmp_path):
    dist = build_fixture_pack(tmp_path / "dist", tmp_path / "work").parent
    key = sign_with_runtime_key(dist / "manifest.json")
    out = tmp_path / "kotlin"
    out.mkdir()
    (out / "test-key.json").write_text(json.dumps(key, indent=1) + "\n")
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(dist))
    handler.log_message = lambda *a: None
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        url = f"http://127.0.0.1:{server.server_address[1]}/manifest.json"
        subprocess.run([str(REPO / "tools/make-pnpack.sh"), url, str(out / "fixture.pnpack")], check=True,
                       env={"PATH": "/usr/bin:/bin", "NO_PROXY": "127.0.0.1", "no_proxy": "127.0.0.1"})
    finally:
        server.shutdown()
    return out


def test_kotlin_reads_pipeline_pack(pnpack_dir):
    if shutil.which("java") is None or not (ANDROID / "gradlew").exists():
        pytest.skip("Java or the Gradle wrapper is not available")
    REPORT.unlink(missing_ok=True)
    r = subprocess.run(
        ["./gradlew", "--max-workers=1", "-Pkotlin.compiler.execution.strategy=in-process", "-q",
         ":core:test", "--tests", "*PipelineFixtureTest", f"-PfixturePack={pnpack_dir}"],
        cwd=ANDROID, capture_output=True, text=True, timeout=1500,
    )
    assert r.returncode == 0, r.stdout[-4000:] + r.stderr[-4000:]
    suite = ET.parse(REPORT).getroot()
    ran = {c.get("name"): c for c in suite.iter("testcase")}
    assert set(ran) == {"installsPipelinePack", "localSearchFindsFixturePoi", "packDataSegmentsMatchKeys",
                        "styleBuildsWithoutHttp"}
    skipped = {n for n, c in ran.items() if c.find("skipped") is not None}
    assert skipped == {"packDataSegmentsMatchKeys"}, f"only the Task 37 test may be skipped: {skipped}"
    assert suite.get("failures") == "0" and suite.get("errors") == "0"
