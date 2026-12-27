# Security policy

## Reporting a vulnerability

**Do not open a public GitHub issue.** Report it privately instead:

- File a private [GitHub Security Advisory](https://github.com/meshtastic/kim4/security/advisories/new).
- Email security@meshtastic.org.

Meshtastic aims to acknowledge reports within five business days and to ship a
fix or mitigation within 90 days, depending on severity. The advisory credits
you unless you'd prefer to remain anonymous.

## Supported versions

kim4 is pre-1.0. Only the latest published release receives security fixes,
and there are no long-term support branches.

## Threat model

kim4 decodes bytes that strangers send over the air. It reads no files, opens no
sockets, and has **zero runtime dependencies**. In scope:

- **Hostile packets.** `Im4.decode` must return `Invalid` or `Unsupported` for any
  input that isn't a valid document. An exception, a hang, or memory use out of
  proportion to the format's limits (listed in the README) is a vulnerability.
- **Supply chain.** `.github/workflows/release.yml` publishes every artifact
  GPG-signed, with build provenance attested for each one. The `vX.Y.Z` tag it
  pushes is annotated and unsigned. Verify signatures if you consume from Maven
  Central.

What an image shows is out of scope: im4 has no notion of who sent it. So is the
format itself, which is [jp-bennett/im4](https://github.com/jp-bennett/im4)'s.
