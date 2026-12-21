<div align="center">

<img width="200" height="200" style="display: block;" src="./images/nefertiti-logo.svg">

# NEFERTITI AI

## Android AI chat client branded for Nefertiti, based on the open-source GPT Mobile project.

<p>
  <a href="https://mailchi.mp/kotlinweekly/kotlin-weekly-431"><img alt="Kotlin Weekly" src="https://img.shields.io/badge/Kotlin%20Weekly-%23431-blue"/></a>
  <img alt="Android" src="https://img.shields.io/badge/Platform-Android-green.svg"/>
  <img alt="GitHub Actions Workflow Status" src="https://img.shields.io/github/actions/workflow/status/vhcjhyy-ctrl/gpt_mobile/debug-build.yml?branch=nefertiti-branding&label=Android%20build">
  <a href="https://hosted.weblate.org/engage/gptmobile/"><img src="https://hosted.weblate.org/widget/gptmobile/gptmobile/svg-badge.svg" alt="Translation status" /></a>
  <a href="https://github.com/vhcjhyy-ctrl/gpt_mobile/releases/"><img alt="GitHub Releases Total Downloads" src="https://img.shields.io/github/downloads/vhcjhyy-ctrl/gpt_mobile/latest-build/total?label=APK%20downloads&logo=github"/></a>
  <a href="https://github.com/vhcjhyy-ctrl/gpt_mobile/releases/latest/"><img alt="GitHub Releases (latest by date)" src="https://img.shields.io/github/v/release/vhcjhyy-ctrl/gpt_mobile?color=black&label=Latest%20build&logo=github"/></a>
</p>


</div>


> This fork retains the upstream GPT Mobile architecture and GPL-3.0 license. Upstream project: https://github.com/Taewan-P/gpt_mobile. The Nefertiti branding and integration work in this branch are custom changes.

## Screenshots

<div align="center">

<img style="display: block;" src="./images/screenshots.webp">

</div>

## Features

- **Chat with multiple models at once**
  - Uses official APIs for each platforms
  - Supported platforms:
    - OpenAI GPT
    - Anthropic Claude
    - Google Gemini
    - Groq
    - Ollama
  - Can customize temperature, top p (Nucleus sampling), and system prompt
  - Custom API URLs, Custom Models are also supported
- **Optional agent tools per provider profile**
  - Native tool calling with OpenAI, OpenAI-compatible/Groq, Anthropic, and Gemini
  - Firecrawl, Perplexity, or Exa web search and hardened URL reading
  - MCP Streamable HTTP servers with public, bearer, or OAuth authentication
  - Parallel runs, persistent traces, cancellation, and foreground progress
  - Existing and newly migrated profiles remain chat-only until tools are assigned
- Local chat history
  - Chat history is **only saved locally**
  - Credentials are encrypted with Android Keystore and excluded from backup/export
  - During chats, requests go only to selected model providers and assigned tools. Opening a profile's Tools dialog may contact every saved MCP server for discovery and may include its bearer or OAuth credential.
- [Material You](https://m3.material.io/) style UI, Icons
  - Supports dark mode, system dynamic theming **without Activity restart**
- Per app language setting for Android 13+
- 100% Kotlin, Jetpack Compose, Single Activity, [Modern App Architecture](https://developer.android.com/topic/architecture#modern-app-architecture) in Android developers documentation


## Agent documentation

See [Agent tools, privacy, and security](docs/agent-tools.md) and the [0.8.0 release notes](docs/release-notes-v0.8.0.md).

If you have any feature requests, please open an issue.


## Install NEFERTITI AI

[**Download the latest NEFERTITI AI Android APK**](https://github.com/vhcjhyy-ctrl/gpt_mobile/releases/latest/download/NEFERTITI-AI.apk)

The download URL is permanent. GitHub Actions rebuilds the APK whenever the `nefertiti-branding` branch is updated and, after a successful build, replaces the APK attached to the `latest-build` release. You do not need a new link for future versions.

These are debug builds intended for testing, not production-signed releases. The link will become available after the first successful automatic build.

## Connect to the Nefertiti engine

1. Open the app, open a chat, then choose **Nefertiti connection** from the overflow menu or tap the voice-message shortcut in the composer.
2. Copy the public registration information shown by the app: `device_id` and `public_key_base64`. Send it to the Nefertiti operator so the public key can be added to the Cloudflare D1 `devices` table with the `push` role and `enabled=1`.
3. Never send or publish a private key. The app creates its Ed25519 identity on-device and encrypts the private key with Android Keystore.
4. After the operator confirms registration and the Nefertiti worker and engine peer are running, grant microphone permission.
5. Tap **تسجيل رسالة صوتية**, speak, then tap **إيقاف التسجيل وإرسال**. The recording is sent as ordered PCM16 little-endian mono 16 kHz frames over the signed WebSocket relay. The capture is capped at 90 seconds.

The voice-message flow is one-shot rather than a continuous full-duplex call: the microphone is released before the relay connection is opened. The app shows the speech-recognition transcript and assistant text reply; MP3 response frames are reordered by `aseq` and played progressively as they arrive. The recognized user transcript and assistant text reply are saved in the current chat history. The raw microphone recording is sent to the relay but is not retained as a local audio attachment.

The optional main-chat text mode is still available from **Nefertiti connection**. It routes new text sends through the signed gateway and stores the user message, assistant reply, and run status in the normal chat history. That text route requires exactly one selected platform and does not support attachments yet; turn the mode off to return to the selected model provider.

The relay runs without `mode=assistant` and forwards events to the connected Nefertiti engine. The app-side integration follows the supplied Nefertiti connection contract v1.3, including the published Ed25519 known-answer signature test vector. The operator must register each device manually; there is no public device-registration endpoint. Live operation and MediaPlayer compatibility still require testing against the registered service on a physical Android device.

The app-side integration follows the supplied Nefertiti connection contract v1.3, including the known-answer Ed25519 signature test vector and ordered, progressive MP3 playback beginning at the first `audio.down` frame. The operator must register each device manually; there is no public device-registration endpoint. Compatibility with the operator's Ed25519 test vector and end-to-end operation still need confirmation against the live service.

## Contributions

Contributions are welcome! The contribution guideline is not yet available, but I will be happy to review it! 💯

For translations, we are using [Hosted Weblate](https://hosted.weblate.org/engage/gptmobile/). If you want your language supported, help us translate the app!

<a href="https://hosted.weblate.org/engage/gptmobile/">
  <img src="https://hosted.weblate.org/widget/gptmobile/gptmobile/multi-auto.svg" alt="Translation status" />
</a>


## Star History

[![Star History Chart](https://star-history.dera.page/svg?repos=Taewan-P/gpt_mobile&type=Timeline)](https://star-history.dera.page/#Taewan-P/gpt_mobile&Timeline)


## License

See [LICENSE](./LICENSE) for details.

[F-Droid Icon License](https://gitlab.com/fdroid/artwork/-/blob/master/fdroid-logo-2015/README.md)
