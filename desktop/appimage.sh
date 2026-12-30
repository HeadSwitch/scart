#!/bin/sh
# Packt den Prototyp in eine einzige Datei. Vorher: gradle createDistributable, am besten mit SCART_JDK=<Temurin 21>.
# Braucht appimagetool im Pfad oder in $APPIMAGETOOL.
set -e
cd "$(dirname "$0")"
d=build/AppDir
rm -rf "$d"; mkdir -p "$d"
cp -r build/compose/binaries/main/app/scart "$d/app"
cp icon.svg "$d/scart.svg"
printf '[Desktop Entry]\nType=Application\nName=Scart\nComment=Filme, Serien und Sender an einem ruhigen Ort\nExec=scart %%f\nIcon=scart\nCategories=AudioVideo;Video;Player;\nMimeType=video/mp4;video/x-matroska;video/webm;video/quicktime;video/x-msvideo;\n' > "$d/scart.desktop"
printf '#!/bin/sh\nexec "$(dirname "$(readlink -f "$0")")/app/bin/scart" "$@"\n' > "$d/AppRun"
chmod +x "$d/AppRun"
ARCH=x86_64 ${APPIMAGETOOL:-appimagetool} --no-appstream "$d" build/Scart-Prototyp-x86_64.AppImage
