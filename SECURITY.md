# Security Policy

## Scope

This module operates within the user's own QQ process, using the user's own
authentication credentials to post to their own Qzone space. It does NOT:

- Access other users' data
- Automate interactions with other accounts
- Bypass platform rate limits for bulk operations
- Extract tokens for unauthorized access

## Known Risks

| Risk | Mitigation |
|------|-----------|
| Account ban (automation detection) | Random publish intervals, daily limits |
| Cookie/token exposure | In-memory only, never logged in full |
| QQ version breaking changes | Multi-path fallback, graceful degradation |
| Malicious fork | GPL-3.0 ensures source availability |

## Reporting Vulnerabilities

If you discover a vulnerability that could expose user credentials:

1. **DO NOT** open a public issue
2. Email: security@[your-domain]
3. Include: affected version, reproduction steps, potential impact

## Data Handling

- MMKV stores only configuration and posting ledger locally
- No data is sent to third-party servers (except the configured投稿 API)
- The module works fully offline if source API is not configured
- Logs never contain full p_skey (truncated to 8 chars)

## Responsible Disclosure Window

We aim to patch confirmed credential-exposure issues within 72 hours.
