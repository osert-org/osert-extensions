<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/readme/wordmark-dark.png">
  <img src=".github/readme/wordmark.png" alt="OSERT Extensions" height="56">
</picture>

<p>The extension store of OSERT Suite: reviewed as source, built by OSERT, listed in a signed catalogue.<br>An <a href="https://osert.org">OSERT</a> project.</p>

</div>

## What it is

OSERT Extensions is the extension store of [OSERT Suite](https://github.com/osert-org/osert-suite).
OSERT Suite reads the catalogue in this repository and lists its extensions under
**Extensions > Store**, where an extension is installed and loaded without restarting the application.

An extension runs with the access of the person who installed it. The store therefore distributes
only what the OSERT project has read and built itself: an extension enters as source, is reviewed,
and is built here from the source this repository keeps. No file built elsewhere is published.

## How it works

| Step | What happens |
|---|---|
| **Source** | Every extension is kept as source in `extensions/<id>/`. A change to an extension is reviewed like its first submission. |
| **Build** | The OSERT project builds the jar from that source. The same source gives the same file, byte for byte, so a build can be repeated and compared. |
| **Release** | The jar is attached to a release of this repository, named `<id>-<version>`. |
| **Catalogue** | `catalogue.json` lists every extension with its version, the address of its jar, the jar's size and its SHA-256. `catalogue.json.sig` is the Ed25519 signature of that file, made with the key that signs the releases of OSERT Suite. |
| **Installation** | OSERT Suite checks the signature before it reads anything in the catalogue, and keeps a downloaded jar only when its size and SHA-256 are the ones the catalogue names. |

What the checks refuse:

- a catalogue or a jar that was changed: the signature or the checksum does not hold;
- an older catalogue offered again: the serial number of a catalogue never goes back;
- a jar from another location: every jar is part of this repository's own releases.

## Contributing

The store is built for extensions written by the community. There are three ways to take part.

**Propose an extension.** Open an issue with what the extension does, who would use it, its licence
and where its source is. Once the proposal is accepted, the source comes in as a pull request that
adds `extensions/<id>/`. The OSERT project reviews it, builds it and adds it to the catalogue.
Your authorship stays on the commits and in the extension's entry.

An extension is accepted when:

- it is of use to people who test web applications;
- it comes as readable source only: no jars, no other binary files, no obfuscated code, no code
  fetched at run time;
- it builds with `./build.sh` against OSERT Suite alone, or names each library it needs with its
  version and checksum;
- it sends requests only through the interfaces OSERT Suite gives an extension, so that the
  user's scope and proxy settings hold;
- it is under an open-source licence that permits the OSERT project to build and distribute it.

**Improve an extension.** A fix or a new function for a listed extension is a pull request against
its folder. It is reviewed and built like a first submission, and the extension's version goes up.

**Review.** Every extension's source is here to be read. A fault, or something an extension does
that its description does not say, is worth an issue. A security problem is reported privately:
see [SECURITY.md](https://github.com/osert-org/osert-suite/blob/main/SECURITY.md) of OSERT Suite.

The contract an extension implements is described in
[CONTRACT.md](https://github.com/osert-org/osert-suite/blob/main/CONTRACT.md) of OSERT Suite.
An extension declares at least one tab.

## Building

A JDK of version 21 or later is needed.

    OSERT_SUITE_JAR=/path/to/osertsuite.jar ./build.sh          # every extension
    OSERT_SUITE_JAR=/path/to/osertsuite.jar ./build.sh <id>     # one extension

Each jar is written to `dist/<id>-<version>.jar`.

    OSERT_SUITE_JAR=/path/to/osertsuite.jar tools/test.sh      # the checks of every extension that has them

## Extensions

| Extension | What it does |
|---|---|
| [Authorisation Analyser](extensions/authorisation-analyser/README.md) | Tests access control across several accounts at once: each account is signed in in a browser of its own, and every request of one is sent again for the others and compared. Installed with OSERT Suite |

## Layout

| Path | Content |
|---|---|
| `extensions/<id>/extension.json` | The extension's name, authors, description, version and licence |
| `extensions/<id>/src/` | Its source, with one class that implements `osertsuite.core.ToolModule` |
| `extensions/<id>/test/` | Its checks, run by `tools/test.sh` |
| `extensions/<id>/README.md` | Its guide |
| `build.sh` | Builds the extensions, the same bytes from the same source |
| `tools/catalogue.py` | Writes `catalogue.json` from the extensions and their built jars |
| `catalogue.json`, `catalogue.json.sig` | The signed catalogue OSERT Suite reads |

## The OSERT projects

- [OSERT Suite](https://github.com/osert-org/osert-suite): a desktop application for web application security testing.
- [OSERT Rules](https://github.com/osert-org/osert-rules): an extended scan rule set for ZAP's engine.
- [OSERT Labs](https://github.com/osert-org/osert-labs): a reproducible test environment of web applications with verified vulnerabilities.
- **OSERT Extensions**: the extension store of OSERT Suite (this repository).

## Licence

The files of this repository are under the GNU Affero General Public License v3.0 (see
[LICENSE](LICENSE)), unless an extension's own folder says otherwise.

---

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/readme/ring-dark.svg">
    <img src=".github/readme/ring-light.svg" alt="" width="44">
  </picture>
</p>
<p align="center">
  <b>OSERT</b><br>
  Open Security Engineering, Research and Training<br>
  Zürcherstrasse 84, 8852 Altendorf SZ, Switzerland<br>
  <a href="https://osert.org">osert.org</a>
</p>
