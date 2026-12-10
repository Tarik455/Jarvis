# Security model

- No arbitrary shell, JavaScript, or accessibility-service execution from model output.
- Third-party app interactions use Android-supported app links/intents.
- Calls and SMS open system UI; the user confirms and completes the action.
- Calendar writes require runtime permission and an explicit user-triggered action.
- Do not request broad SMS, call-log, contacts, microphone, or accessibility permissions unless a reviewed feature truly requires them.
- Never collect passwords, session cookies, private message databases, or hidden microphone/camera recordings.
