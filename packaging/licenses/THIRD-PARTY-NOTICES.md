# CAML Third-Party Notices

CAML itself is licensed under GPL-3.0-only. Release packages also contain the
following third-party components:

| Component | Version | License | Packaged |
|---|---|---|---|
| Azul Zulu OpenJDK runtime | 25 | GPL-2.0 with Classpath Exception | yes |
| OpenJFX (JavaFX) | 25.0.3 | GPL-2.0 with Classpath Exception | yes |
| Gson | 2.15.0 | Apache-2.0 | yes |
| Log4j API and Log4j Core | 2.26.1 | Apache-2.0 | yes |
| TwelveMonkeys ImageIO WebP and dependencies | 3.15.3 | BSD-3-Clause | yes |
| Error Prone annotations | 2.50.0 | Apache-2.0 | yes, transitive |
| JUnit Jupiter | 6.1.3 | EPL-2.0 | test only |
| ArchUnit | 1.4.1 | Apache-2.0 | test only |

The Linux and Windows packages use Azul Zulu, an OpenJDK derivative under the
GPL-2.0-with-Classpath-Exception license. Zulu-specific `DISCLAIMER` and
`readme.txt` files are installed under `Zulu/` and are copied from the Zulu JDK
used to build the package.

The packaged runtime contains additional module notices under `JDK/`
(`runtime/legal/` in the Windows app-image). Full Apache-2.0 and BSD-3-Clause
texts are installed alongside this notice. Log4j's NOTICE text is installed as
`Log4j-NOTICE.txt`; the OpenJFX license is installed as
`OpenJFX-GPL-2.0-CE.txt`.

CAML does not bundle Minecraft client jars, assets, libraries or other game
resources. Minecraft is a trademark of Mojang Studios; CAML is not affiliated
with Mojang or Microsoft.

Project source: https://github.com/CrimsonSirius/CAML
