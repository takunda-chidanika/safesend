# Third-party software

Licences can change between versions, so each one was compared with the exact version pinned in the build files. Do this again when a version changes. "Partly" says what was not read.

| Software | Licence | Confirmed for pinned version |
|---|---|---|
| OpenJDK runtime, Eclipse Temurin builds (Java 17, 21 and 25). The images also hold Alpine packages under their own licences | GPL 2.0 with Classpath Exception | Yes, 17.0.21.1, 21.0.13.1 and 25.0.5.1 |
| Spring Boot | Apache 2.0 | Yes, 4.2.1 |
| Spring Cloud Gateway (gateway) | Apache 2.0 | Yes, 5.1.1 |
| Bouncy Castle (gateway, brought in by Spring Cloud) | MIT | Yes, 1.86 |
| Spring Security, with Nimbus JOSE + JWT, which contains Gson (wallet service, gateway, case service) | Apache 2.0 | Yes, 7.2.1 and 10.9.1 |
| Spring Security OAuth 2 client, with Nimbus OAuth 2.0 SDK, Content Type, LangTag and JCIP annotations (case service) | Apache 2.0 | Yes, 7.2.1, 11.38.2, 2.3, 1.7 and 1.0-1 |
| json-smart and accessors-smart (case service, brought in by the Nimbus OAuth 2.0 SDK) | Apache 2.0 | Yes, both 2.6.1 |
| ASM (case service, brought in by accessors-smart) | BSD 3-Clause | Yes, 9.11.1 |
| Hibernate ORM | Apache 2.0 | Yes, 7.4.18 |
| Flyway, the open source libraries `flyway-core` and `flyway-database-postgresql` | Apache 2.0 | Yes, 12.11.0 |
| Apache Kafka, server and client. The server image also holds parts under EPL 2.0 and CDDL 1.1, and holds operating system packages under their own licences, some of them GPL | Apache 2.0 | Yes, 4.4.0 |
| Keycloak | Apache 2.0 | Yes, 26.8.4 |
| PostgreSQL. The image also holds operating system packages under their own licences, some of them GPL | PostgreSQL Licence | Yes, 18.7 |
| NGINX. The official Alpine image also holds Alpine packages under their own licences, some of them GPL | BSD 2-Clause | Yes, 1.30.9 |
| Angular (web app) | MIT | Yes, 22.3.4 |
| Angular CLI and build tools (web build only) | MIT | Yes, 22.3.2 |
| Angular Material and CDK (web app) | MIT | Yes, 22.3.5 |
| keycloak-js, RxJS (web app) | Apache 2.0 | Yes, 26.2.5 and 7.8.2 |
| tslib (web app) | 0BSD | Yes, 2.9.1 |
| Roboto font, from `@fontsource/roboto` (web app) | SIL Open Font License 1.1 | Yes, 6.0.1 |
| Vitest, jsdom (web tests only) | MIT | Yes, 5.1.2 and 31.3.0 |
| TypeScript (web build only) | Apache 2.0 | Yes, 6.0.3 |
| Lightning CSS (web build only) | MPL 2.0 | Yes, 1.33.0 |
| caniuse-lite, browser data (web build only) | CC BY 4.0 | Yes, 1.0.30001835 |
| Other libraries the web build and tests bring. None of them is under GPL, AGPL, SSPL or a source available licence | MIT, ISC, Apache 2.0, BSD 2-Clause, BSD 3-Clause, Blue Oak 1.0.0 | Yes, versions in `web/package-lock.json` |
| Playwright, as `@playwright/test` (browser test only) | Apache 2.0 | Yes, 1.66.1 |
| Libraries inside Playwright (browser test only) | MIT, ISC, Apache 2.0, BSD 2-Clause, BSD 3-Clause, Blue Oak 1.0.0, and CC BY 4.0 for caniuse-lite | Yes, versions in the `.LICENSE` files inside the packages |
| Google Chrome for Testing, with Widevine. Each person who runs the browser test downloads it with `npx playwright install`. It is never in this repository or in SafeSend. Accepted by the owner on 27 December 2026 | Google's own terms, not open source as a whole. Its credits list many licences, a few parts under GPL | Partly, 161.0.8219.4. Its credits were not read completely |
| FFmpeg, downloaded together with that browser and not used by the test | LGPL 2.1 or later | Yes, the build that Playwright 1.66.1 downloads |
| Angular skills for coding agents by Google (`.claude/skills/angular-developer`, `.claude/skills/angular-new-app`). Text below | MIT | Yes, version 1.0. Compared with Google's copy: the two main files, not the reference files |
| FastAPI, with annotated-doc, annotated-types, AnyIO, h11, Pydantic, pydantic-core and typing-inspection | MIT | Yes, 0.168.5 and the versions in `fraud-service/requirements.txt` |
| Uvicorn, Starlette, Click, idna (fraud service) | BSD 3-Clause | Yes, 0.58.0, 1.11.2, 8.5.1 and 3.22 |
| PyJWT (fraud service) | MIT | Yes, 2.15.1 |
| cryptography (fraud service) | Apache 2.0 or BSD 3-Clause | Yes, 51.0.1 |
| OpenSSL, inside cryptography. The package has no licence file for it, so it was read in the OpenSSL project | Apache 2.0 | Yes, 4.1.1 |
| Rust libraries inside cryptography | MIT, Apache 2.0, BSD 3-Clause, Unicode 3.0 and Apache 2.0 with LLVM exception. One, `self_cell` 1.3.0, is offered under Apache 2.0 or GPL 2.0 and used under Apache 2.0 | Yes, versions in the parts list inside the package |
| cffi, with libffi inside (fraud service). The package has no licence file for libffi, so it was read in the libffi project | MIT No Attribution, and MIT for libffi | Yes, 2.1.1. libffi 3.4.6, the version that the build recipe of cffi names |
| pycparser (fraud service) | BSD 3-Clause | Yes, 3.12 |
| aiokafka, asyncpg, OpenTelemetry API (fraud service) | Apache 2.0 | Yes, 0.15.0, 0.32.0 and 1.46.2 |
| OpenAI Python library (fraud service, loaded only if the AI is on) | Apache 2.0 | Yes, 3.76.1 |
| httpx2 and httpcore2, brought in by the OpenAI library (fraud service) | BSD 3-Clause | Yes, 2.18.2 |
| jiter and truststore, brought in by the OpenAI library (fraud service) | MIT | Yes, 0.21.0 and 0.10.5 |
| sniffio, brought in by the OpenAI library (fraud service) | MIT or Apache 2.0 | Yes, 1.3.1 |
| Rust libraries inside jiter | MIT, Apache 2.0, BSD 2-Clause, Unicode 3.0 and Apache 2.0 with LLVM exception. One, `r-efi` 6.0.0, is offered under MIT, Apache 2.0 or LGPL 2.1 and used under MIT | Yes, versions in the parts list inside the package |
| httpx2-jsfetch, only for Python inside a browser. It is in the requirements files but is never installed here | BSD 3-Clause | Yes, 1.0 |
| typing-extensions (fraud service) | PSF License 2.0 | Yes, 4.16.0 |
| pytest, jsonschema, and the MIT libraries they and Testcontainers bring: attrs, charset-normalizer, iniconfig, jsonschema-specifications, pluggy, referencing, rpds-py, urllib3 (fraud tests only) | MIT | Yes, versions in `fraud-service/requirements-dev.txt` |
| Testcontainers for Python, pytest-asyncio, docker, requests (fraud tests only) | Apache 2.0 | Yes, 4.16.0, 1.5.0, 7.2.0 and 2.34.2 |
| packaging (fraud tests only) | Apache 2.0 or BSD 2-Clause | Yes, 26.4 |
| Pygments, wrapt, python-dotenv (fraud tests only) | BSD 2-Clause, BSD 2-Clause, BSD 3-Clause | Yes, 2.21.1, 2.5.2 and 1.2.5 |
| certifi (fraud tests only) | MPL 2.0 | Yes, 2026.11.20 |
| Excalifont, Lilita One and Nunito fonts (embedded in `documentation/system-design.svg`). Text below | SIL Open Font License 1.1 | Yes, 1.000, 1.002 and 3.602 |
| Testcontainers, ArchUnit (tests only). Both contain other libraries, which were not checked one by one | MIT, Apache 2.0 | Yes, 2.0.5 and 1.5.1 |
| json-schema-validator by networknt (tests only) | Apache 2.0 | Yes, 3.0.9 |
| JUnit (tests only) | EPL 2.0 | Yes, 6.1.3 |
| Apache Tomcat (inside Spring Boot). It holds some schema files under CDDL 1.0 and EPL 2.0 | Apache 2.0 | Yes, 11.0.30 |
| HikariCP, Jackson, Micrometer (inside Spring Boot) | Apache 2.0 | Yes, 7.1.0, 3.1.9 (annotations 2.21) and 1.18.1 |
| Byte Buddy, Commons Lang, Commons Logging, Hibernate Models, Hibernate Validator, Jakarta Inject API, Log4j API and its bridge, Swagger Core (inside the Java services) | Apache 2.0 | Yes, versions in the built services |
| ClassMate, Jakarta Validation API, JBoss Logging, JSpecify, lz4-java, SnakeYAML, SnakeYAML Engine, snappy-java (inside the Java services) | Apache 2.0 | Partly. Read only from the description that each library publishes |
| Jakarta Persistence API (inside the Java services) | EPL 2.0 or Eclipse Distribution License 1.0, used under the second | Yes, 3.2.0 |
| JAXB with TXW2, Jakarta XML Binding API, Jakarta Activation API, Angus Activation (inside the Java services) | Eclipse Distribution License 1.0, which is BSD 3-Clause | Yes, versions in the built services |
| Checker Framework annotations, HdrHistogram (inside the Java services) | MIT, and BSD 2-Clause or CC0 1.0 | Yes, 3.55.1 and 2.2.2 |
| ANTLR runtime, iStack, SLF4J, WebJars Locator, zstd-jni (inside the Java services) | BSD 3-Clause, Eclipse Distribution License 1.0, MIT, MIT, BSD 2-Clause | Partly. Read only from the description that each library publishes |
| Logback (inside Spring Boot) | EPL 2.0 or LGPL 2.1, used under EPL | Yes, 1.6.8 |
| AspectJ Weaver (inside Spring Boot) | EPL 2.0 | Yes, 1.9.27 |
| Jakarta Annotations and Transactions APIs (inside Spring Boot) | EPL 2.0 or GPL 2.0 with Classpath Exception, used under EPL | Yes, 3.0.0 and 2.0.1 |
| springdoc-openapi with Swagger UI. Swagger UI holds parts under MIT, BSD 3-Clause and MPL 2.0 | Apache 2.0 | Yes, 3.3.1 and 5.36.0 |
| PostgreSQL JDBC driver | BSD 2-Clause | Yes, 42.7.15 |
| Python image of the fraud service. It also holds operating system packages under their own licences, some of them GPL | PSF License 2.0 | Yes, 3.13.18 |
| Python image, jsonschema (checks and tests only). The image also holds operating system packages under their own licences, some of them GPL | PSF License 2.0, MIT | Yes, 3.14.11 and 4.26.0 |
| Node.js image (web build only). It also holds Alpine packages and other parts under their own licences | MIT | Yes, 24.24.0 |
| Maven Wrapper (`mvnw`, `mvnw.cmd` and `.mvn/wrapper` in the three Java services). It downloads Apache Maven 3.10.2. Text below | Apache 2.0 | Yes, 3.3.4 |

Product names belong to their owners. Using them here does not suggest endorsement.

**Rule:** ask the repository owner before adding anything under GPL, AGPL, SSPL, a "source available" licence, or no licence at all.

## Licence texts for files copied into this repository

### Angular skills, in `.claude/skills/angular-developer` and `.claude/skills/angular-new-app`

Copyright 2026 Google LLC. The licence of the Angular project, where these skills are kept:

```text
The MIT License

Copyright (c) 2010-2026 Google LLC. https://angular.dev/license

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```

### Maven Wrapper, in `wallet-service`, `gateway` and `case-service`

Licensed under Apache 2.0. The full text is in `documentation/licences/Apache-2.0.txt`. The notice of the project:

```text
Apache Maven Wrapper
Copyright 2013-2022 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (http://www.apache.org/).

The original idea and initial implementation of the maven-wrapper module is derived
from the Gradle Wrapper which was written originally by Hans Dockter and Adam Murdoch.
Copyright 2007 the original author or authors.
```

### Fonts, inside `documentation/system-design.svg`

```text
Excalifont: Copyright (c) 2024 by Excalidraw. All rights reserved.

Lilita One: Copyright (c) 2011 Juan Montoreano (juan@remolacha.biz),
with Reserved Font Name Lilita

Nunito: Copyright 2014 The Nunito Project Authors (https://github.com/googlefonts/nunito)

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
http://scripts.sil.org/OFL

-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font creation
efforts of academic and linguistic communities, and to provide a free and
open framework in which fonts may be shared and improved in partnership
with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded,
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply
to any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software components as
distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to, deleting,
or substituting -- in part or in whole -- any of the components of the
Original Version, by changing formats or by porting the Font Software to a
new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed, modify,
redistribute, and sell modified and unmodified copies of the Font
Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components,
in Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the corresponding
Copyright Holder. This restriction only applies to the primary font name as
presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created
using the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```
