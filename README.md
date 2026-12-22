<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="LOGOS/logo%20svetle.svg">
  <img src="LOGOS/logo%20cele.svg" alt="Logo Gypri Dílna" width="110">
</picture>

# Gypri Dílna 2.0

Přístupový systém, inventář a tisk štítků pro školní dílnu.

[![Stáhnout pro Android](https://img.shields.io/github/v/release/Gypri-Dilna/gypridilna-app-2.0?style=for-the-badge&label=St%C3%A1hnout%20pro%20Android&labelColor=2f353e&color=3aa398)](https://github.com/Gypri-Dilna/gypridilna-app-2.0/releases/latest)

[Webová aplikace](https://access.gypridilna.cz) · [Všechny verze](https://github.com/Gypri-Dilna/gypridilna-app-2.0/releases) · [Tiskový agent](#tiskový-agent)

</div>

## Funkce

- **Vstup do dílny:** správa RFID čipů včetně jednorázových a časově omezených, odemykání na dálku, servisní režim a historie průchodů s exportem do CSV.
- **Inventář:** položky s kategoriemi, množstvím a umístěním, interaktivní plán dílny a fotografie regálů.
- **QR skener:** naskenovaná položka se otevře v telefonu, nebo rovnou na spárovaném počítači.
- **Štítky:** tisk jednotlivě i hromadně z fronty na tiskárně Brother PT-D460BTVP.
- **Uživatelé:** přihlášení přes Google nebo heslem a oprávnění nastavitelná pro každého zvlášť.

## Aplikace pro Android

Vyžaduje Android 7.0 nebo novější.

1. Otevřete [nejnovější verzi](https://github.com/Gypri-Dilna/gypridilna-app-2.0/releases/latest) v telefonu a stáhněte soubor `.apk`.
2. Otevřete ho a povolte instalaci z neznámých zdrojů, pokud se na to Android zeptá.
3. Přihlaste se. Tím se zpřístupní i widget, dlaždice a NFC odemykání.

Od verze 1.3.0 aplikace sama nabídne aktualizaci, jakmile vyjde nová verze.

Oproti webu má navíc widget na plochu, dlaždici v rychlém nastavení, vlastní rychlý skener a odemykání přiložením telefonu k NFC štítku. Na štítek zapište adresu `https://access.gypridilna.cz/quick-unlock`.

## Tiskový agent

Běží na počítači s Windows, ke kterému je přes USB připojená tiskárna Brother PT-D460BTVP.

1. Stáhněte a rozbalte [Gypri_PrintAgent_Package.zip](https://github.com/Gypri-Dilna/gypridilna-app-2.0/raw/main/Gypri_PrintAgent_Package.zip).
2. Spusťte `Instalovat_bPAC.exe`. Nainstaluje vše potřebné a nabídne spouštění po startu Windows.

Podrobný postup je v souboru [NAVOD_K_INSTALACI.txt](NAVOD_K_INSTALACI.txt).

## Vývoj

Potřebujete Python 3 a Node.js 22.

```bash
git clone https://github.com/Gypri-Dilna/gypridilna-app-2.0.git
cd gypridilna-app-2.0

# Backend (Flask, port 5000)
pip install -r requirements.txt
python app.py

# Frontend (Vite, port 3000), v druhém terminálu
npm install
npm run dev
```

Pro produkci spusťte `npm run build`. Flask pak sám servíruje složku `dist`.

Při prvním spuštění vznikne účet `admin` s výchozím heslem z `app.py`. Hned po přihlášení ho změňte.

| Proměnná prostředí | Účel |
|---|---|
| `GOOGLE_CLIENT_ID` | Přihlášení přes Google. Lze nastavit i v aplikaci. |
| `JWT_SECRET` | Klíč pro podpis přihlášení. Bez něj se vytvoří `jwt_secret.key`. |
| `PRINT_AGENT_URL` | Adresa tiskového agenta, výchozí `http://127.0.0.1:5001`. |

### Vydání nové verze pro Android

```bash
git tag v1.4.0
git push origin v1.4.0
```

GitHub Actions aplikaci sestaví, vyzkouší na emulátorech a zveřejní mezi verzemi ke stažení.

## Kódy umístění

Každá položka má kód ve tvaru `XY-ZAAA`, například `91-0001`.

| Část | Význam |
|---|---|
| `X` | Regál nebo stěna (1–9) |
| `Y` | Sektor nebo police |
| `Z` | Box, 0 znamená volně na polici |
| `AAA` | Číslo položky v daném boxu |

<details>
<summary>Rozmístění regálů v dílně</summary>

| Regál | Umístění | Obsah |
|---|---|---|
| 1 | Západní stěna, vlevo nahoře | Dřevoobrábění a truhlárna |
| 2 | Severní stěna, uprostřed | Spojovací materiál |
| 3 | Východní stěna, vpravo nahoře | Kovoobrábění a zámečnická dílna |
| 41–43 | Středové stoly | Elektronika, pájení a laboratorní přístroje |
| 5 | Jižní stěna, uprostřed | 3D tisk a filamenty |
| 61–67 | Vstupní stěna u dveří | Nářadí pro rychlý přístup |
| 7 | Střed západní stěny | Měřicí technika a speciální nářadí |
| 81–83 | Spodní část západní stěny | Velkoobjemové materiály |
| 91 | Východní stěna | Skladová sekce A |
| 92 | Západní stěna, vedle regálu 1 | Skladová sekce B |

</details>
