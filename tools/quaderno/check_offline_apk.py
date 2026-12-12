"""Verifica locale dell'APK Quaderno. Non usa ADB e non installa nulla."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


PACKAGE = "dev.pampa.pampanotes.quaderno"
LAUNCHER = PACKAGE + ".QuadernoActivity"
RECORDER = PACKAGE + ".capture.NotebookCaptureService"
PDF = "dev.antigravity.fluidengine.viewer.pdf.FluidPdfService"
RECEIVER_PERMISSION = PACKAGE + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
PERMISSIONS = {
    RECEIVER_PERMISSION,
    "android.permission.RECORD_AUDIO",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
}


def run_tool(directory, name, *arguments):
    extension = (".bat" if name == "apksigner" else ".exe") if os.name == "nt" else ""
    program = directory / (name + extension)
    if not program.is_file():
        raise ValueError(f"Manca lo strumento {program}")
    return subprocess.run(
        [str(program), *map(str, arguments)], check=True,
        stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace", timeout=120
    ).stdout


def manifest(tree):
    # Le righe di aapt2 distinguono elementi e attributi per livello.
    root = ET.Element("root")
    parents = [(-1, root)]
    for line in tree.splitlines():
        element = re.match(r"^(\s*)E: (\S+)", line)
        if element:
            indent = len(element[1])
            while parents[-1][0] >= indent:
                parents.pop()
            child = ET.SubElement(parents[-1][1], element[2])
            parents.append((indent, child))
            continue
        attribute = re.match(r'^\s*A: (?:.*:)?(\w+)(?:\([^)]*\))?=(?:"([^"]*)"|(\S+))', line)
        if attribute:
            parents[-1][1].set(attribute[1], attribute[2] if attribute[2] is not None else attribute[3])
    return root.find("manifest")


def validate(node):
    if node is None or node.get("package") != PACKAGE:
        raise ValueError("Identificatore diverso da quello di Quaderno")
    permissions = {item.get("name") for item in node if item.tag.startswith("uses-permission")}
    if permissions != PERMISSIONS:
        raise ValueError("Permessi diversi da quelli della variante offline")
    declarations = [item for item in node.findall("permission") if item.get("name") == RECEIVER_PERMISSION]
    if len(declarations) != 1 or declarations[0].get("protectionLevel") not in {"0x00000002", "signature"}:
        raise ValueError("Il permesso privato dei ricevitori deve richiedere la firma dell’app")
    app = node.find("application")
    if (app is None or app.get("name") != "android.app.Application"
            or app.get("debuggable") != "true" or app.get("allowBackup") != "false"):
        raise ValueError("Configurazione dell'applicazione diversa dalla variante di prova")
    if any(app.findall(tag) for tag in ("receiver", "provider", "activity-alias")):
        raise ValueError("Trovati componenti non previsti nella variante offline")
    activities = app.findall("activity")
    if (len(activities) != 1 or activities[0].get("name") != LAUNCHER
            or activities[0].get("exported") != "true"
            or not any(intent.find("action[@name='android.intent.action.MAIN']") is not None
                       and intent.find("category[@name='android.intent.category.LAUNCHER']") is not None
                       for intent in activities[0].findall("intent-filter"))):
        raise ValueError("Attività iniziale inattesa")
    services = app.findall("service")
    if (len(services) != 2 or {item.get("name") for item in services} != {RECORDER, PDF}
            or any(item.get("exported") != "false" for item in services)):
        raise ValueError("Servizi inattesi o esportati")
    pdf = next(item for item in services if item.get("name") == PDF)
    if pdf.get("isolatedProcess") != "true":
        raise ValueError("Il servizio PDF non risulta isolato")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", type=Path, help="Cartella della versione degli Android SDK Build Tools")
    args = parser.parse_args()
    tools = args.build_tools
    if tools is None:
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        if not sdk:
            parser.error("Indica --build-tools oppure imposta ANDROID_HOME")
        tools = Path(sdk) / "build-tools" / "36.0.0"
    apk = args.apk.resolve(strict=True)
    tree = run_tool(tools, "aapt2", "dump", "xmltree", apk, "--file", "AndroidManifest.xml")
    validate(manifest(tree))
    run_tool(tools, "apksigner", "verify", apk)
    run_tool(tools, "zipalign", "-c", "-P", "16", "4", apk)
    digest = hashlib.sha256()
    with apk.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    print(PACKAGE)
    print(f"SHA-256 {digest.hexdigest()}")
    print("Manifesto, firma e allineamento ZIP verificati.")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(error, file=sys.stderr)
        sys.exit(1)
