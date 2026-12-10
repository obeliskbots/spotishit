# Security Policy

## Supported versions

Security fixes are made for the newest release published at
[obeliskbots.us/spotishit](https://obeliskbots.us/spotishit). Older releases are not updated; the app
offers the newest version from Home.

## Reporting a vulnerability

Please do not report security problems in public issues, discussions or pull requests.

Report them privately through GitHub's
[private vulnerability reporting](https://docs.github.com/en/code-security/security-advisories/guidance-on-reporting-and-writing-information-about-vulnerabilities/privately-reporting-a-security-vulnerability)
on this repository (**Security → Report a vulnerability**). Include:

- the affected version and component (app, TV app, plugin host, an extension interface);
- the steps or a proof of concept that shows the problem;
- the impact you expect, for example data exposure or code execution.

You will receive an acknowledgement within seven days. We will keep you informed while we work on a
fix and credit you in the release notes unless you prefer to stay anonymous.

## Scope

In scope:

- the Spotishit app and its Android TV flavor;
- the plugin host: discovery, signature checks, consent, the sandbox and the AIDL interfaces;
- the encrypted phone and TV pairing and sync protocol;
- the extension catalog verification and the update check.

Out of scope:

- third-party extensions, which are maintained in their own repositories;
- the services that extensions connect to;
- problems that need a rooted device, an unlocked bootloader or physical access to an unlocked
  phone.
