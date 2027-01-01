# Changelog

What each release changed for you, newest first. Each line is a commit's summary, linked to its full description and diff. Releases before 3.0.4 are described by their release commits.

## 4.1.1 - 2027-01-01

### Fixes

- Warn once if the header named in `client-ip-header` carries a list of addresses ([`359f274`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/359f2741892272506cda0121035142340607568e))
- Require vpndetection 7.2.0, which brings in Jackson 2.23.1 and fixes a rule such as `is_vpn: [true, false]` that blocked every visitor ([`059eb8e`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/059eb8e3b84606d3360a913f75fcc061c6efc6e8))
- Stop at startup when a block condition is missing its dash in YAML or its index in a properties file ([`560c793`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/560c793c20525cd655c1d28166fab0131eb0f41b))
- Leave that check out when your application supplies its own `Core` ([`7454ad8`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/7454ad85ffaa3ce451d9119b70aa52882500e8ce))
- Stop at startup when YAML reads a country or region code such as `NO` or `ON` as a boolean ([`5c91432`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/5c9143239f1448996b3b404274c3f52c9c527a6d))

## 4.1.0 - 2026-12-25

### Features

- Warn at startup of a vpndetection property the starter does not read ([`cc5af3c`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/cc5af3c1db880f2aefe960b1b2ef74475fc92515))

### Fixes

- skip-paths matches the path the server routed on ([`03af058`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/03af058491a902640ebc69fd06d20c513ce70c3a))
- Conditions: a list mixing true or false with text is refused at start, and the README says to quote country codes ([`2424959`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/2424959f9512096e5d6cb7cbe9da4f8e17114de8))
- Raise Jackson to 2.23.1 ([`9f05d64`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/9f05d64f09c24022b861cd5689d57fba4b154290))
- Read a property left empty as unset ([`9b3d7e7`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/9b3d7e7e9fdfdf3ce0f60647ef9356f7fb02e041))
- Match a condition on a member that is text of digits, such as carrier.mcc ([`0c07811`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/0c07811db0b9db2d127954dfaca14918ffa38116))

## 4.0.1 - 2026-12-05

### Features

- Require vpndetection 7.1.0: ISP Proxy IP's members and a spent quota's log ([`31e16e4`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/31e16e4d5d20cb541c92b0b5292c828d1beb2a95))

### Fixes

- Read a repeated X-Forwarded-For as one list ([`4cc87bd`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/4cc87bdae3a5c61cacfc71a8b16560feefc8d18c))

## 4.0.0 - 2026-12-01

### Breaking changes

- Require vpndetection 7.0.0: a capped lookup fails open and is logged ([`e5e0dd9`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/e5e0dd9645fe1cb926546eca708b84e47498a5fb))

### Features

- Let a verified crawler through with allow-bots ([`be3e6fc`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/be3e6fc990dff610c90961815e0906441d076cef))

### Fixes

- Read a list in a YAML block condition as any-of ([`5f3679d`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/5f3679d0617e7b849f584000ec2696e9875b8e73))
- Say what a key adds: the hosting, CDN and proxy flags ([`e49fd47`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/e49fd478293a267b0d787e700f1a85c328ba5577))

## 3.0.24 - 2026-11-11

### Features

- Require vpndetection 6.13.0: a lookup without a key answers more ([`c1b50d7`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/c1b50d7837e9373af308871d6763932977eb7c33))

## 3.0.23 - 2026-11-07

### Features

- Require vpndetection 6.12.0: downloads take the build a webhook names ([`dcbf59c`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/dcbf59c8fa657c228efdfd1c4db0a47b9bda5e0d))

## 3.0.22 - 2026-11-07

### Fixes

- Require vpndetection 6.11.1: the device poll no longer asks again at its deadline ([`82f0bfc`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/82f0bfcb639ef55369b49305541d5a5bb7528bc6))

## 3.0.21 - 2026-11-02

### Features

- Require vpndetection 6.11.0: httpclient and httpmime no longer reach the app ([`7c11ed9`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/7c11ed9d65f0ca0cfe0865e70cf51f8baa73dc0a))

## 3.0.20 - 2026-10-30

### Fixes

- Require vpndetection 6.10.1: a negative retry count per call is refused ([`88a6307`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/88a6307fd2221d855059f7d15f39c34f12221dcd))

## 3.0.19 - 2026-10-26

### Fixes

- Require vpndetection 6.10.0, which reads dates as RFC 3339 alone and refuses a null or an unknown license type ([`4ab4bff`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/4ab4bff9d3efbda71711e225fe86e8583767e871))

## 3.0.18 - 2026-10-24

### Fixes

- Require vpndetection 6.9.1: block conditions match on location and asn ([`65a7980`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/65a79807094c1c02635abea4c124b43dff39ee07))

## 3.0.17 - 2026-10-20

### Features

- Require vpndetection 6.9.0: lookup results carry location() and asn() ([`f3f4d36`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/f3f4d36ae0593eb83d2ef96e2ad6e7ed4963c27e))

## 3.0.16 - 2026-10-20

### Fixes

- Require vpndetection 6.8.0: client_id_issued_at is 64-bit ([`ae0b5c2`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/ae0b5c237dee1ddaa2b392e2656da266f89c7914))

## 3.0.15 - 2026-10-19

### Fixes

- Require vpndetection 6.7.0: num_ports and num_proxies in the pubproxy detail ([`e6967c8`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/e6967c8b0b102cfe3619ae8c98a40c6160d6de75))

## 3.0.14 - 2026-10-18

### Fixes

- Require vpndetection 6.6.0: isPubproxy, and answers read strictly ([`a1ae374`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/a1ae3740873e8af15a3af9dd616df0526ab9c5a0))

## 3.0.13 - 2026-10-17

### Fixes

- Require vpndetection 6.5.0: Retry-After read strictly, the key trimmed ([`97feea2`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/97feea22b279318679d1aaac85aa029c59a3de2a))

## 3.0.12 - 2026-10-16

### Fixes

- Require vpndetection 6.4.2: the spec re-pinned to 2026.10.15 ([`be1906d`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/be1906d04c4f4cd8c4ede2b0f23ca2e3af0f5ac9))

## 3.0.11 - 2026-10-12

### Fixes

- Send no key when the API key variable is unset, and warn at startup ([`2d19103`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/2d191031b954c6ad3f6afe3606e14ec969b88128))

## 3.0.10 - 2026-10-10

### Fixes

- Require vpndetection 6.4.1: the spec re-pinned to 2026.10.09 ([`a362f0b`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/a362f0b5d747fbbabf7e2a975aa43b926e7b0cdc))

## 3.0.9 - 2026-10-04

### Fixes

- Require vpndetection 6.4.0: a huge Retry-After no longer holds a call ([`a0eb14d`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/a0eb14d654ab5833526a7af468b103ea29470fcc))

## 3.0.8 - 2026-10-01

### Fixes

- Require vpndetection 6.3.3 and jackson 2.22.3, past two denial-of-service advisories ([`a721c6a`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/a721c6a951ca419224e0d27c4aa0c5248519d5a4))

## 3.0.7 - 2026-09-30

### Fixes

- Require vpndetection 6.3.2: concurrent requests from one visitor share one lookup ([`6a33d57`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/6a33d57b208bba01cf6badd3d54c21754e504292))

## 3.0.6 - 2026-09-30

### Fixes

- Require vpndetection 6.3.1: an IPv4-mapped visitor is looked up as the IPv4 address it carries ([`b94a06f`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/b94a06f9cbbd9960fb9d56eb1c979d19fe845d07))

## 3.0.5 - 2026-09-27

### Features

- Require vpndetection 6.3.0: OauthMetadata carries clientIdMetadataDocumentSupported ([`c911961`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/c911961f422a60c2c1879596fd442d6dafaadcf3))

## 3.0.4 - 2026-09-22

### Fixes

- Raise the base floor to vpndetection 6.2.2 ([`3664399`](https://github.com/vpndetection-io/sdk-java-spring-boot/commit/3664399d8720d1270d77deebee096a0bd3693c1d))
