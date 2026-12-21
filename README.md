# [<img src="https://s3.vpndetection.io/vpndetection-public/brand/mark.svg" alt="VPNDetection" height="28"/>](https://vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) VPNDetection Spring Boot Starter

[![Maven Central](https://img.shields.io/maven-central/v/io.vpndetection/vpndetection-spring-boot-starter.svg)](https://central.sonatype.com/artifact/io.vpndetection/vpndetection-spring-boot-starter)
[![license](https://img.shields.io/github/license/vpndetection-io/sdk-java-spring-boot.svg)](LICENSE)

The official Spring Boot starter for the [VPNDetection](https://vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) API: it checks each visitor's IP for VPN, Tor and proxy use, and can block them with a 403.

It classifies the visitor behind each request: VPN, residential proxy, Tor, hosting, CDN or relay. It hands the answer to your controllers. Blocking is opt-in.

## Getting Started

```xml
<dependency>
    <groupId>io.vpndetection</groupId>
    <artifactId>vpndetection-spring-boot-starter</artifactId>
    <version>4.0.1</version>
</dependency>
```

Requires Java 17 or newer and Spring Boot 3 or 4.

**Start with a free API key**, no card needed: create one in the [console](https://app.vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) and set it below. A free key returns the core fields on its organization's quota: the VPN flag, Tor and relay detection, the hostname, and `location` and `asn` to the country. Past the quota, each lookup fails with `QUOTA_EXCEEDED` until the quota resets ([When a lookup fails](#when-a-lookup-fails)). A paid plan answers more fields, each plan its own set ([pricing](https://vpndetection.io/pricing?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot)): the hosting, CDN and proxy flags and the provider behind each flag among them. A field your plan does not answer is absent from the answer.

```yaml
# application.yml
vpndetection:
  api-key: ${VPNDETECTION_API_KEY}
```

If `VPNDETECTION_API_KEY` is unset, Spring leaves `${VPNDETECTION_API_KEY}` as written. The starter does not send that text as a key, and a warning at startup names the variable.

The filter auto-configures itself. Read the answer anywhere downstream:

```java
@GetMapping("/")
String index(HttpServletRequest request) {
    return VPNDetectionFilter.lookup(request)
            .flatMap(Lookup::result)
            .filter(r -> r.isVpn().orElse(false))
            .map(r -> "Hello, VPN user")
            .orElse("Hello");
}
```

By default nothing is blocked. Every request gets an answer and your own code decides what to do with it, since whether a VPN visitor is a problem depends on what they're doing.

## Blocking

Set a `block-condition` and a matching request is answered with `403` and never reaches your controllers.

```yaml
vpndetection:
  api-key: ${VPNDETECTION_API_KEY}
  block-condition:
    - is_vpn: true
```

A condition is written in the shape of a served answer, keyed by the same names the API uses, and only the members you name are considered. That lets it reach the evidence, not just the flags:

```yaml
block-condition:
  - is_vpn: true
    vpn: { provider: nordvpn }        # one provider
  - is_resproxy: true
    resproxy: { hits: { gte: 5 } }    # a numeric threshold
```

The list is OR: any one entry blocking is enough. Values are matched by equality, strings without regard to case. A list *value* means any-of. A map of `gte`/`gt`/`lte`/`lt` compares numbers, and every bound you give must hold, so two of them are a range. Members set to `false` or `null` are ignored, so a condition states the signals you act on; one that constrains nothing would match every request, and is refused when the context starts rather than silently blocking all your traffic.

Quote country and region codes in YAML. YAML reads an unquoted `NO` (Norway) as `false`, so `country: [NO, SE]` does not say what it looks like: the starter refuses such a list when the context starts, and a lone `country: NO` too. Write `country: ["NO", "SE"]`.

In Java, build conditions with `Bound.gte(5).andLt(100)` and define your own `Core` bean: a typo in a bound is then a compile error rather than a silently ignored key.

Replace the refusal by defining your own `VPNDetectionFilter` bean; the auto-configuration backs off to it.

### Let a verified crawler through

From 4.0.0, `allow-bots: true` sends each request's own `User-Agent` with its lookup when it names a crawler, and a request whose answer verifies it, Googlebot from one of Google's own addresses, is never refused, whatever the block condition matches; the answer is still on the request. A spoofed agent is refused as before. Not every plan answers the verdict ([pricing](https://vpndetection.io/pricing?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot)), and the filter says so once if an answer comes back without one.

```yaml
vpndetection:
  api-key: ${VPNDETECTION_API_KEY}
  allow-bots: true
  block-condition:
    - is_bot: true
```

## Where the client address comes from

Get this setting right, or none of the above works.

By default the filter uses `HttpServletRequest#getRemoteAddr`, the socket peer. **The servlet API has no trusted-proxy setting of its own.** Behind nginx, a load balancer, or a CDN, every visitor arrives wearing your proxy's address, and that is the address that gets checked: VPN visitors pass unnoticed, and if it is a hosting address, a hosting rule blocks everyone. nginx on the same machine is `127.0.0.1` and a load balancer usually has a private address, which the filter answers locally without a lookup, flagging nobody and logging a warning.

Spring Boot's own answer is the one to reach for first, because it rewrites `getRemoteAddr` before this filter ever runs:

```yaml
server:
  forward-headers-strategy: native
```

On Tomcat, Spring Boot's default server, `native` hands the header to Tomcat's `RemoteIpValve`. It believes `X-Forwarded-For` only when the connection comes from one of `server.tomcat.remoteip.internal-proxies` (every private and loopback address unless you narrow it), and reads the header from the right, so a visitor cannot choose their own address. Do not use `framework` for this: Spring's `ForwardedHeaderFilter` takes the left-most `X-Forwarded-For` entry from whoever connects, and the visitor writes that one, because nginx, AWS's Application Load Balancer and Cloudflare append to the header rather than replace it.

For an edge that writes the address into its own header, name it:

```yaml
vpndetection:
  client-ip-header: CF-Connecting-IP
```

That header is read from every connection, whatever your proxy settings, so name it only when your edge is the one way in: let only its published address ranges reach the app, or have your own proxy drop the header from every other connection. Otherwise a visitor who reaches the app directly picks the address that gets looked up.

Name a header that holds one address, as `CF-Connecting-IP` does. `X-Forwarded-For` holds a list, and from 4.0.1 the filter reads every line of it, so the lookup sends the whole list, the API answers 400, and the request passes as a failed lookup, or is blocked with `fail-closed: true`.

A callable cannot live in YAML, so anything more exotic, a chain depth or your own logic, means defining a `Function<HttpServletRequest, String>` bean named `vpndetectionIpSelector`. Every bean here is `@ConditionalOnMissingBean`, so yours replaces ours rather than colliding with it.

If the address resolves to a private one, the filter says so once. That is expected locally and is the signal to fix your configuration anywhere else.

## When a lookup fails

The request is let through, and the reason is on `lookup.error()`. Our outage should not become yours, so a network failure, an exhausted quota or a rejected key all fail open. Set `fail-closed: true` to block instead. Private addresses are answered locally and never fail, so this will not lock you out in development.

A key whose organization's quota is spent, or a paid key past its overage cap, is refused by the API with a 429 without `Retry-After`, until the quota resets or the cap is raised. That is a failed lookup: `lookup.result()` is empty, no `block-condition` is evaluated, and `lookup.error()` is `QUOTA_EXCEEDED`. The request passes, or is blocked with `fail-closed: true`.

From 4.0.0, an answer whose `cap_reached` is true (none is today) is a failed lookup too, with `lookup.error()` `QUOTA_EXCEEDED` and status 200, and the filter logs it at error level, naming `quota_exceeded`, at most once a minute. From 4.0.1, a spent quota's 429 is logged the same way, once a minute however many requests it refuses.

## Cost and latency

Answers are cached for an hour, so a returning visitor costs nothing, and private addresses never leave the process. A cache miss is one request to our API, bounded at 2500 ms by default and not retried: on a request path, failing open fast beats holding a visitor while we retry.

Skip what you do not care about:

```yaml
vpndetection:
  skip-paths: ["/actuator/**", "/static/**"]
```

Beyond a few million distinct visitors a day, stop calling the API per request: [download the dataset](https://vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot#databases) and look addresses up locally instead.

## Absent is not false

A free key's answer leaves out `isHosting()`, `isCdn()` and the four proxy flags (from 4.0.1, `isIspproxy()` and `ispproxy()` too), and of the detail behind each flag answers only Tor's and relay's. A member your plan does not include is an empty `Optional`, which means "not in your plan" rather than "checked, and no".

```java
result.isHosting().orElse(false)   // when you only want the flag
```

A `block-condition` naming a member your plan does not serve can never match, so the filter warns once instead of failing silently. Set `on-missing-field: throw` to make it an error.

## Other Libraries

There are official VPNDetection client libraries available for many languages including PHP, Python, Go, Java, Ruby, and many popular frameworks such as Django, Rails, and Laravel. See our GitHub at https://github.com/vpndetection-io for more.

## About VPNDetection

VPN Detection API: Accurate anonymity detection identifying VPNs, residential proxies, hosting servers, Tor nodes, CDNs, relays and more.

[<picture><source media="(prefers-color-scheme: dark)" srcset="https://s3.vpndetection.io/vpndetection-public/brand/logo-dark.svg"><img src="https://s3.vpndetection.io/vpndetection-public/brand/logo.svg" alt="VPNDetection" height="40"/></picture>](https://vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot)

## License

This project is licensed under the [MIT License](LICENSE).
