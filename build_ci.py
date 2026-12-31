#!/usr/bin/env python3
"""CI manual APK build for B Browser Nova (Nova engine prototype).

Why not Gradle? In this sandbox, Java processes cannot open TCP
connections (the egress policy intercepts them), so Gradle cannot
download AGP/GeckoView. The Gradle project in this folder is the
canonical build for a normal machine; this script produces the same
APK from the same source with aapt2 + javac + d8 + apksigner, the
same pattern the live B Browser APK uses. Dependencies are the exact
GeckoView 162.0.20261218144139 AAR plus its POM dependency tree,
downloaded with curl into deps/.
"""
import os
import shutil
import subprocess
import sys
import zipfile
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.abspath(__file__))
BT = os.environ["BUILD_TOOLS"]
AJAR = os.environ["ANDROID_JAR"]
JAVA_HOME = os.environ.get("JAVA_HOME", "")
WORK = os.path.join(ROOT, "build-manual")
OUT_APK = os.path.join(ROOT, "BBrowserEngine-0.3.0.apk")
PACKAGE = "com.bulbuli.browser.engine"
ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"
ET.register_namespace("android", "http://schemas.android.com/apk/res/android")
ET.register_namespace("tools", "http://schemas.android.com/tools")


def run(cmd, env_extra=None):
    print("+", " ".join(cmd[:6]), "..." if len(cmd) > 6 else "")
    env = dict(os.environ)
    if JAVA_HOME:
        env["JAVA_HOME"] = JAVA_HOME
        env["PATH"] = os.path.join(JAVA_HOME, "bin") + ":" + env["PATH"]
    if env_extra:
        env.update(env_extra)
    subprocess.run(cmd, check=True, env=env)


def fetch_deps():
    """Download GeckoView + resolved dependency tree (exact versions)."""
    import urllib.request
    deps_dir = os.path.join(ROOT, "deps")
    resolved_dir = os.path.join(deps_dir, "resolved")
    os.makedirs(resolved_dir, exist_ok=True)
    gecko = "geckoview-arm64-v8a-162.0.20261218144139.aar"
    gecko_path = os.path.join(deps_dir, gecko)
    if not os.path.exists(gecko_path):
        url = ("https://maven.mozilla.org/maven2/org/mozilla/geckoview/"
               "geckoview-arm64-v8a/162.0.20261218144139/" + gecko)
        print("download", url)
        urllib.request.urlretrieve(url, gecko_path)
    with open(os.path.join(ROOT, "deps.txt")) as f:
        coords = [line.strip() for line in f if line.strip()]
    for coord in coords:
        group, artifact, version = coord.split(":")
        if any(os.path.basename(p).startswith(artifact + "-" + version)
               for p in os.listdir(resolved_dir)):
            continue
        if group.startswith("androidx.") or group.startswith("com.google.android"):
            base = "https://dl.google.com/dl/android/maven2/"
        else:
            base = "https://repo1.maven.org/maven2/"
        path = group.replace(".", "/") + "/" + artifact + "/" + version + "/"
        got = False
        for ext in ("aar", "jar"):
            name = artifact + "-" + version + "." + ext
            try:
                print("download", base + path + name)
                urllib.request.urlretrieve(base + path + name,
                                           os.path.join(resolved_dir, name))
                got = True
                break
            except Exception as e:
                print("  not", ext, e)
        if not got:
            raise SystemExit("dependency download failed: " + coord)



def main():
    fetch_deps()
    if os.path.isdir(WORK):
        shutil.rmtree(WORK)
    for sub in ("aars", "compiled", "gen", "classes", "dex", "assets", "lib/arm64-v8a"):
        os.makedirs(os.path.join(WORK, sub), exist_ok=True)

    # ---- collect dependency AARs/jars -------------------------------------
    aar_files = [os.path.join(ROOT, "deps",
                 "geckoview-arm64-v8a-162.0.20261218144139.aar")]
    resolved = os.path.join(ROOT, "deps/resolved")
    jar_files = []
    for name in sorted(os.listdir(resolved)):
        path = os.path.join(resolved, name)
        if name.endswith(".aar"):
            aar_files.append(path)
        elif name.endswith(".jar") and name != "listenablefuture-1.0.jar":
            jar_files.append(path)  # guava already contains ListenableFuture

    lib_packages = []
    res_dirs = []
    service_files = {}
    for aar in aar_files:
        stem = os.path.splitext(os.path.basename(aar))[0]
        dest = os.path.join(WORK, "aars", stem)
        os.makedirs(dest, exist_ok=True)
        with zipfile.ZipFile(aar) as z:
            z.extractall(dest)
        manifest = os.path.join(dest, "AndroidManifest.xml")
        if os.path.exists(manifest):
            pkg = ET.parse(manifest).getroot().get("package")
            if pkg and pkg != PACKAGE:
                lib_packages.append((pkg, manifest))
        if os.path.isdir(os.path.join(dest, "res")) and os.listdir(
                os.path.join(dest, "res")):
            res_dirs.append(os.path.join(dest, "res"))
        classes = os.path.join(dest, "classes.jar")
        if os.path.exists(classes):
            jar_files.append(classes)
        libs_dir = os.path.join(dest, "libs")
        if os.path.isdir(libs_dir):
            for name in os.listdir(libs_dir):
                if name.endswith(".jar"):
                    jar_files.append(os.path.join(libs_dir, name))
        # native libs + assets
        jni = os.path.join(dest, "jni/arm64-v8a")
        if os.path.isdir(jni):
            for name in os.listdir(jni):
                if name.endswith(".so"):
                    shutil.copy(os.path.join(jni, name),
                                os.path.join(WORK, "lib/arm64-v8a", name))
        assets = os.path.join(dest, "assets")
        if os.path.isdir(assets):
            for dirpath, _dirs, files in os.walk(assets):
                for name in files:
                    src = os.path.join(dirpath, name)
                    rel = os.path.relpath(src, assets)
                    dst = os.path.join(WORK, "assets", rel)
                    os.makedirs(os.path.dirname(dst), exist_ok=True)
                    shutil.copy(src, dst)

    # META-INF/services from all jars (kotlinx-coroutines etc.)
    for jar in jar_files:
        try:
            with zipfile.ZipFile(jar) as z:
                for name in z.namelist():
                    if name.startswith("META-INF/services/") and not name.endswith("/"):
                        content = z.read(name).decode("utf-8", "ignore")
                        service_files.setdefault(name, set()).update(
                            line.strip() for line in content.splitlines()
                            if line.strip() and not line.strip().startswith("#"))
        except zipfile.BadZipFile:
            print("skip bad jar", jar)

    # ---- manifest merge ----------------------------------------------------
    our_manifest = os.path.join(ROOT, "app/src/main/AndroidManifest.xml")
    tree = ET.parse(our_manifest)
    root = tree.getroot()
    root.set("package", PACKAGE)
    app_el = root.find("application")
    app_el.set(ANDROID + "extractNativeLibs", "true")
    seen_top = set()
    for el in root:
        seen_top.add((el.tag, el.get(ANDROID + "name")))
    seen_app = set()
    for el in app_el:
        seen_app.add((el.tag, el.get(ANDROID + "name")))

    for pkg, manifest in lib_packages:
        lib_root = ET.parse(manifest).getroot()
        for el in lib_root:
            if el.tag == "application":
                for attr, value in el.attrib.items():
                    if attr in (ANDROID + "zygotePreloadName",
                                ANDROID + "appComponentFactory"):
                        app_el.set(attr, value)
                for child in el:
                    name = child.get(ANDROID + "name") or ""
                    if name.startswith("."):
                        child.set(ANDROID + "name", pkg + name)
                        name = pkg + name
                    key = (child.tag, name)
                    if key in seen_app:
                        continue
                    seen_app.add(key)
                    app_el.append(child)
            elif el.tag in ("uses-permission", "uses-feature",
                            "uses-library", "queries", "permission"):
                key = (el.tag, el.get(ANDROID + "name"))
                if el.tag != "queries" and key in seen_top:
                    continue
                seen_top.add(key)
                root.insert(list(root).index(app_el), el)
    # strip tools: attributes and resolve ${applicationId}
    for el in root.iter():
        for attr in list(el.attrib):
            if attr.startswith(TOOLS):
                del el.attrib[attr]
            elif "${applicationId}" in el.attrib[attr]:
                el.attrib[attr] = el.attrib[attr].replace(
                    "${applicationId}", PACKAGE)
    merged_manifest = os.path.join(WORK, "AndroidManifest.xml")
    tree.write(merged_manifest, encoding="utf-8", xml_declaration=True)
    print("library packages:", ", ".join(p for p, _ in lib_packages))

    # ---- resources ---------------------------------------------------------
    compiled = []
    all_res = [os.path.join(ROOT, "app/src/main/res")] + res_dirs
    for i, res in enumerate(all_res):
        out = os.path.join(WORK, "compiled", f"res{i}.zip")
        run([os.path.join(BT, "aapt2"), "compile", "--dir", res, "-o", out])
        compiled.append(out)
    unsigned = os.path.join(WORK, "unsigned.apk")
    extra = ":".join(p for p, _ in lib_packages)
    run([os.path.join(BT, "aapt2"), "link", "-o", unsigned, "-I", AJAR,
         "--manifest", merged_manifest,
         "--java", os.path.join(WORK, "gen"),
         "--extra-packages", extra,
         "--auto-add-overlay",
         "--min-sdk-version", "26", "--target-sdk-version", "35",
         "--version-code", "7", "--version-name", "0.3.3"] + compiled)

    # ---- compile -----------------------------------------------------------
    sources = []
    for dirpath, _dirs, files in os.walk(os.path.join(ROOT, "app/src/main/java")):
        sources += [os.path.join(dirpath, f) for f in files if f.endswith(".java")]
    for dirpath, _dirs, files in os.walk(os.path.join(WORK, "gen")):
        sources += [os.path.join(dirpath, f) for f in files if f.endswith(".java")]
    classpath = ":".join([AJAR] + jar_files)
    run([os.path.join(JAVA_HOME, "bin/javac") if JAVA_HOME else "javac", "-encoding", "UTF-8",
         "-source", "17", "-target", "17", "-cp", classpath,
         "-d", os.path.join(WORK, "classes")] + sources)
    app_jar = os.path.join(WORK, "app.jar")
    with zipfile.ZipFile(app_jar, "w", zipfile.ZIP_DEFLATED) as z:
        for dirpath, _dirs, files in os.walk(os.path.join(WORK, "classes")):
            for name in files:
                full = os.path.join(dirpath, name)
                z.write(full, os.path.relpath(full, os.path.join(WORK, "classes")))

    # ---- dex ---------------------------------------------------------------
    run([os.path.join(BT, "d8"), "--release", "--min-api", "26",
         "--lib", AJAR, "--output", os.path.join(WORK, "dex"),
         app_jar] + jar_files,
        env_extra={"_JAVA_OPTIONS": "-Xmx1536m"})

    # ---- assemble ----------------------------------------------------------
    assembled = os.path.join(WORK, "assembled.apk")
    shutil.copy(unsigned, assembled)
    with zipfile.ZipFile(assembled, "a") as z:
        dex_dir = os.path.join(WORK, "dex")
        for name in sorted(os.listdir(dex_dir)):
            if name.endswith(".dex"):
                z.write(os.path.join(dex_dir, name), name,
                        compress_type=zipfile.ZIP_DEFLATED)
        assets_dir = os.path.join(WORK, "assets")
        for dirpath, _dirs, files in os.walk(assets_dir):
            for name in files:
                full = os.path.join(dirpath, name)
                # Gecko expects omni.ja STORED, not deflated
                # (Mozilla bug 1428128; Fenix/geckoview_example set
                # noCompress 'ja'). Deflated omni.ja can fail startup.
                z.write(full, "assets/" + os.path.relpath(full, assets_dir),
                        compress_type=zipfile.ZIP_STORED)
        lib_dir = os.path.join(WORK, "lib/arm64-v8a")
        for name in sorted(os.listdir(lib_dir)):
            z.write(os.path.join(lib_dir, name), "lib/arm64-v8a/" + name,
                    compress_type=zipfile.ZIP_DEFLATED)
        for name, providers in service_files.items():
            z.writestr(name, "\n".join(sorted(providers)) + "\n",
                       compress_type=zipfile.ZIP_DEFLATED)

    aligned = os.path.join(WORK, "aligned.apk")
    run([os.path.join(BT, "zipalign"), "-f", "4", assembled, aligned])

    # ---- sign: CI debug keystore (prototype; NOT the Bulbuli upload key) --
    keystore = os.path.join(WORK, "ci-debug.keystore")
    keytool = os.path.join(JAVA_HOME, "bin/keytool") if JAVA_HOME else "keytool"
    run([keytool, "-genkeypair", "-keystore", keystore,
         "-storepass", "android", "-keypass", "android",
         "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048",
         "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US"])
    run([os.path.join(BT, "apksigner"), "sign",
         "--ks", keystore,
         "--ks-pass", "env:KS_PASS", "--key-pass", "env:KEY_PASS",
         "--ks-key-alias", "androiddebugkey",
         "--out", OUT_APK, aligned],
        env_extra={"KS_PASS": "android", "KEY_PASS": "android"})
    print("APK:", OUT_APK, os.path.getsize(OUT_APK), "bytes")


if __name__ == "__main__":
    main()
