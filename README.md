# LocQ Messenger

Zero-SIM Bluetooth mesh messenger and Cardo Packtalk Edge-style Dynamic Mesh Communication (DMC) intercom with end-to-end encryption (`X25519` + `AES-256-GCM`), hold-and-forward routing, self-destructing messages, jamming evasion, and cross-platform support for **Windows**, **Ubuntu/Linux**, and **Android** (with built-in GitHub Releases OTA updates).

## License
Licensed under **AGPL-2.0** (see [LICENSE](LICENSE)).

## Quick Start (Windows)
```powershell
cd locq-messenger
.\setup.ps1
erl -pa ebin -s locq_app start
```
Open `http://localhost:8080` in your browser. Run `.\setup.ps1 -Update` anytime to update dependencies.

## Quick Start (Ubuntu / Debian)
```bash
cd locq-messenger
./setup.sh
erl -pa ebin -s locq_app start
```
Open `http://localhost:8080` in your browser. Run `./setup.sh --update` anytime to update dependencies.

## Android App & OTA Updates
- Project path: `locq-messenger/android/`
- Uses the same Bluetooth RFCOMM Service UUID (`e2e010c9-0001-4000-8000-00805f9b34fb`) and `locq_wire` binary framing as the Windows/Ubuntu node.
- Built-in **OTA Update** button checks `https://api.github.com/repos/bkoustoov-oss/locq-messenger/releases/latest` and installs the latest `.apk` release.
- Pushing a `v*` tag triggers `.github/workflows/ci-release.yml` to build the APK and publish a GitHub Release automatically.
