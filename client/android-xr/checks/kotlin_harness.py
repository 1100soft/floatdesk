"""Compile production Kotlin files together with platform substitutes and run them on the JVM.

The Android and Jetpack XR libraries cannot run on a development machine, so a check compiles the
real production files it is about, unchanged, next to small stand-ins for the platform types they
mention. Everything is joined into one Kotlin file without a package. That is why production
sources lose their package line, their Android imports and their own qualified names here.

A typical check is:

    from kotlin_harness import production, run_check

    run_check("GrabGuideCheck", production("MonitorMesh.kt", "MeshBlocks.kt", "GrabGuide.kt") + '''
    fun main() { check(...) }
    ''')

Sources are named by file name only, so moving a file between packages does not touch any check.
`scripts/verify.py` runs each check with the directory holding the Kotlin compiler jars as its
first argument.
"""

import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

SOURCE_ROOT = Path(__file__).parents[1] / "app/src/main/java/dev/floatdesk/client"

# Imports that resolve on a plain JVM. Android and app imports are dropped: the first are replaced
# by substitutes, the second by sharing one file.
_JVM_IMPORT = re.compile(r"import (kotlin|java)\.")
# Annotations that only inform Android tooling and whose types do not exist on the JVM.
_ANDROID_ANNOTATION = re.compile(
    r"@(?:file:)?(?:android\.annotation\.)?(?:SuppressLint|OptIn|RequiresApi)\([^)]*\)[ \t]*\n?"
)
_APP_QUALIFIER = re.compile(r"\bdev\.floatdesk\.client\.(?:[a-z]\w*\.)*(?=[A-Za-z])")


def find_source(name: str) -> Path:
    """Return the production file called `name`, whichever package directory holds it."""
    matches = sorted(SOURCE_ROOT.rglob(name))
    if len(matches) != 1:
        raise SystemExit(f"Expected one production source {name}, found {matches}")
    return matches[0]


def source_text(name: str) -> str:
    """Return a production file as written, for the few checks that guard its wording."""
    return find_source(name).read_text()


def production(*names: str, rename: dict[str, str] | None = None) -> str:
    """Return whole production files ready to be joined into a check.

    `rename` replaces text before joining, for a check whose substitutes already use a name that
    the production file gives to something else. A replacement that no longer matches is an error.
    """
    joined = []
    for name in names:
        source = source_text(name)
        for old, new in (rename or {}).items():
            if old not in source:
                raise SystemExit(f"{name} no longer contains {old!r}")
            source = source.replace(old, new)
        joined.append(_joinable(source))
    return "".join(joined)


def _joinable(source: str) -> str:
    source = _ANDROID_ANNOTATION.sub("", source)
    lines = [
        line
        for line in source.splitlines()
        if not line.startswith("package ")
        and (not line.startswith("import ") or _JVM_IMPORT.match(line))
    ]
    kept = "\n".join(
        line if line.startswith("import ") else _APP_QUALIFIER.sub("", line)
        for line in lines
    )
    return kept + "\n"


def _imports_first(code: str) -> str:
    """Kotlin accepts imports only at the top, and joined sources each bring their own."""
    lines = code.splitlines()
    imports = sorted({line.strip() for line in lines if line.startswith("import ")})
    body = [line for line in lines if not line.startswith("import ")]
    return "\n".join(imports + body) + "\n"


def run_check(
    name: str,
    code: str,
    *arguments: object,
    extra_sources: dict[str, str] | None = None,
    libraries: tuple[str, ...] = (),
    classpath: tuple[str, ...] = (),
) -> None:
    """Compile `code` as `<name>.kt` and run its `main`, failing if either step fails.

    `arguments` are passed to `main`. `extra_sources` maps further file names to their text, for
    substitutes that need a package of their own. `libraries` names additional jars from the
    compiler directory by prefix, such as "kotlinx-coroutines-core-jvm".
    `classpath` supplies compiled platform implementations needed by a particular check.
    """
    compiler = Path(sys.argv[1])
    jars = [
        str(next(compiler.glob(f"{prefix}-*.jar")))
        for prefix in ("kotlin-stdlib", *libraries)
    ]
    jars.extend(classpath)
    with tempfile.TemporaryDirectory(prefix="floatdesk-check-") as directory:
        sources = {f"{name}.kt": _imports_first(code), **(extra_sources or {})}
        paths = []
        for file_name, text in sources.items():
            path = Path(directory) / file_name
            path.write_text(text)
            paths.append(str(path))
        subprocess.run(
            [
                "java",
                "-Xmx512m",
                "-cp",
                str(compiler / "*"),
                "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                "-no-stdlib",
                "-no-reflect",
                "-classpath",
                ":".join(jars),
                "-d",
                directory,
                *paths,
            ],
            check=True,
        )
        subprocess.run(
            [
                "java",
                "-cp",
                ":".join([directory, *jars]),
                f"{name}Kt",
                *map(str, arguments),
            ],
            check=True,
        )


def android_json(directory: Path) -> Path:
    """Compile Android's own org.json into `directory` and return it for use as a classpath.

    The SDK's android.jar contains stub methods and cannot exercise JSON behavior.
    """
    local = Path(__file__).parents[1] / "local.properties"
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk and local.exists():
        sdk = next(
            (
                line.split("=", 1)[1]
                for line in local.read_text().splitlines()
                if line.startswith("sdk.dir=")
            ),
            None,
        )
    root = Path(sdk) if sdk else Path.home() / "Android/Sdk"
    candidates = sorted(
        root.glob("sources/android-*/org/json"),
        key=lambda path: tuple(map(int, re.findall(r"\d+", path.parents[1].name))),
    )
    if not candidates:
        raise SystemExit("Install Android SDK Sources to run this check (org/json)")
    sources = []
    for original in candidates[-1].glob("*.java"):
        source = directory / original.name
        code = re.sub(
            r"^import (?:static )?(?:android|libcore)\..*;\n",
            "",
            original.read_text(),
            flags=re.M,
        )
        code = re.sub(
            r"@(?:UnsupportedAppUsage|SystemApi|NonNull|Nullable)(?:\([^)]*\))?",
            "",
            code,
        )
        source.write_text(code)
        sources.append(str(source))
    subprocess.run(["javac", "-d", str(directory), *sources], check=True)
    return directory
