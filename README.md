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
