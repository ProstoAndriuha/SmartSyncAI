# SmartSync AI Android 2.0.1

Aplicație nativă pentru Android 8.0+ (API 26–35), fără Java separată sau cont nou. Folosește serverul local și același cont de test ca aplicația desktop. Directorul se acordă o singură dată prin selectorul Android; asocierea se păstrează la relansare și actualizare.

Pentru Obsidian: în fiecare dispozitiv conectează același proiect la directorul vault-ului de pe acel dispozitiv. Pe Android, Obsidian trebuie să folosească același director acordat aplicației SmartSync. Se sincronizează notițele Markdown, subdirectoarele, configurația și atașamentele. Maximum 3000 de fișiere/proiect și 16 MiB/fișier, conform serverului. Editarea externă în Obsidian este permisă; rezervările colegilor opresc publicarea, dar Android SAF nu poate interzice altor aplicații să tasteze în propriile editoare. Variantele aflate în conflict se păstrează pentru alegere sau propunere AI.

Modul rapid verifică proiectele aproximativ la două secunde și folosește o notificare persistentă. Android poate opri lucrul în fundal; Android 15 limitează serviciile dataSync la șase ore pe 24 ore. Aplicația respectă oprirea și păstrează verificarea periodică prin JobScheduler, minimum aproximativ 15 minute, în funcție de sistem și conexiune. Reînceperea modului rapid se face când aplicația este redeschisă. Nu se promite sincronizare instantanee în modul economisire sau după «Force stop».

Din proiect se pot opri/reporni sincronizarea, deconecta directorul, părăsi proiectul, vedea participanții, schimba rolurile permise, invita prin link/nume, consulta istoricul, restaura o versiune și decide propuneri AI. Oprirea și deconectarea păstrează fișierele. Istoricul local și sesiunile sunt private aplicației; tokenul este criptat cu Android Keystore. SHA-256, versiunea proiectului și jurnalul SQLite protejează descărcările și înlocuirile întrerupte. Directoarele inaccesibile/în curs de încărcare nu sunt tratate drept ștergere a conținutului.

Instalează ediția locală pe un emulator sau telefon conectat prin USB. Rulează `adb reverse tcp:18796 tcp:18796` pentru a conecta aplicația la serverul de test de pe calculator. Ediția locală are un identificator separat de aplicație.

## Construire

Setează ANDROID_SDK_ROOT spre SDK cu platforms/android-35 și build-tools/35.0.0. Rulează ./android/build.sh cu JDK 21, Bash și Python 3. Implicit, APK-ul este semnat cu o cheie locală de dezvoltare. Pentru distribuție, setează SMARTSYNC_ANDROID_KEYSTORE, SMARTSYNC_ANDROID_KEY_ALIAS (implicit release), SMARTSYNC_ANDROID_KEYSTORE_PASSWORD și, dacă diferă, SMARTSYNC_ANDROID_KEY_PASSWORD. Păstrează cheia de distribuție în afara proiectului și folosește aceeași cheie pentru toate actualizările.

APK: `android/build/SmartSyncAI-Android.apk`. Pentru instrumentare, `SMARTSYNC_ANDROID_TEST=1 ./android/build.sh` scrie în `build-qa`; apoi rulează `./android/qa/build.sh`. Ambele variante folosesc API-ul local la același port.

## Verificări

Instrumentarea separată din qa/ nu intră în APK-ul utilizatorului. Verifică accesul SAF persistent, două sesiuni ale aceluiași cont, upload/download, atașamente binare și căi Unicode, conflictul unui buffer vechi, alegerea explicită, ștergere cu istoric, pauză/reluare și recuperare după întreruperea înlocuirii. Două instanțe de emulator verifică transferul pe același cont în ambele direcții. Instalarea pe un telefon fizic se verifică separat.
