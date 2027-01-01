# [<img src="https://s3.vpndetection.io/vpndetection-public/brand/mark.svg" alt="VPNDetection" height="28"/>](https://vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) VPNDetection Spring Boot Starter

[![Maven Central](https://img.shields.io/maven-central/v/io.vpndetection/vpndetection-spring-boot-starter.svg)](https://central.sonatype.com/artifact/io.vpndetection/vpndetection-spring-boot-starter)
[![license](https://img.shields.io/github/license/vpndetection-io/sdk-java-spring-boot.svg)](LICENSE)

A Spring Boot starter: add it, set a key, and any controller can ask whether the visitor came through a VPN, Tor or a proxy. It looks each request's IP address up with [VPNDetection](https://vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) before your code runs, and refuses nobody until you write down whom.

## Getting Started

```xml
<dependency>
    <groupId>io.vpndetection</groupId>
    <artifactId>vpndetection-spring-boot-starter</artifactId>
    <version>4.1.0</version>
</dependency>
```

It takes Spring Boot 3 or 4 on Java 17 or newer, in a Spring MVC app. In a WebFlux app it stays off, so call the [Java library](https://docs.vpndetection.io/sdks/java?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) there.

Make a free key in the [console](https://app.vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot), with no card, set `VPNDETECTION_API_KEY` to it, and name it in `application.yml`:

```yaml
vpndetection:
  api-key: ${VPNDETECTION_API_KEY}
```

Spring Boot finds that variable even without the line. Keep it so the startup warning names the variable if you forget to set it.

Say you run a site for classified ads, and somebody posts one:

```java
import io.vpndetection.Result;
import io.vpndetection.middleware.Lookup;
import io.vpndetection.spring.VPNDetectionFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ListingController {
    @PostMapping("/listings")
    String publish(HttpServletRequest request) {
        Result seller = VPNDetectionFilter.lookup(request).flatMap(Lookup::result).orElse(null);
        if (seller == null) {
            return "record";   // no answer came: publish it, marked unchecked
        }
        if (seller.isRelay().orElse(false)) {
            return "allow";    // an iPhone on Private Relay, or somebody at work
        }
        if (seller.isTor().orElse(false)) {
            return "refuse";
        }
        if (seller.isVpn().orElse(false)) {
            return "ask";      // a code by email before the ad goes live
        }
        return "allow";
    }
}
```

Keep the `null` branch. Once your quota is used there is no `Result`, and a controller that calls `orElseThrow()` instead answers every seller with a 500.

## First, make sure it sees the visitor

The filter asks about `getRemoteAddr()`, which behind nginx or a load balancer is your own proxy. Everything then works, and nobody is ever on a VPN. Spring Boot can put the visitor's address there before the filter reads it:

```yaml
server:
  forward-headers-strategy: native
```

On Tomcat this believes `X-Forwarded-For` only from private and loopback addresses, and reads it from the right, past the part a visitor can write. If your own proxy has a public address, name it in `server.tomcat.remoteip.internal-proxies`, a regular expression that replaces that default. On Kubernetes, Spring Boot turns `native` on by itself. The other value, `framework`, takes the left end of the header from anyone, so a visitor can claim to be `1.1.1.1`.

Your laptop is a loopback address too, so now you can try the controller as anybody:

```bash
curl -X POST -H "X-Forwarded-For: 37.120.217.240" http://localhost:8080/listings   # ask: a VPN in Berlin
curl -X POST -H "X-Forwarded-For: 162.120.218.42" http://localhost:8080/listings   # allow: a relay in Seoul
curl -X POST -H "X-Forwarded-For: 192.42.116.16" http://localhost:8080/listings    # refuse: Tor
```

Behind Cloudflare, `native` stops at Cloudflare's own address. That one is public, so nothing in the log tells you that no visitor is being checked. Name its header instead:

```yaml
vpndetection:
  client-ip-header: CF-Connecting-IP
```

That header is believed from every connection, so do it only where Cloudflare is the one way in. It has to hold a single address. A list such as `X-Forwarded-For` makes the lookup fail. The starter warns you once, without writing the addresses to the log. For anything cleverer, define a `Function<HttpServletRequest, String>` bean called `vpndetectionIpSelector`.

In production, a log line saying the client address "is not a public address" means that a proxy of yours is being looked up. It is written once, so look near the first request. [The visitor's address](https://docs.vpndetection.io/get-started/visitor-address?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) has the setting for other proxies and CDNs.

## Refuse before the controller runs

What has no exceptions can go in `application.yml`:

```yaml
vpndetection:
  block-condition:
    - is_tor: true
    - is_vpn: true
      location: { country: ["NO", "SE"] }
    - dcproxy: { providers_num: { gte: 2 } }
```

Any entry is enough to refuse, everything inside one has to be true, and a list as a value means any of these. So this refuses Tor, VPN servers in Norway and Sweden, and a server that two or more proxy services use (on a plan that answers `dcproxy`). Names are the API's own. The visitor gets a `403` with `{"error":"access denied"}`.

Quote country and region codes. YAML reads a bare `NO` as `false` and `ON` as `true`. Either one stops the app at startup. Quote postal and mobile network codes too, since YAML reads a bare `02134` as the number 1116.

`false` is ignored in a condition, so it can't say "unless". `is_hosting: true` with `is_relay: false` beside it still refuses iPhone users whose relay runs on a server, and a rule on `is_resproxy` or `is_mobproxy` refuses some more of them. Rules on those three belong in the controller, under the relay check.

To show a page rather than JSON, replace the filter's answer. `sendError` hands over to Spring Boot's error page, `error/403.html` if you have one:

```java
@Bean
VPNDetectionFilter vpndetectionFilter(Core<HttpServletRequest> core) {
    return new VPNDetectionFilter(core, (request, response, lookup) -> response.sendError(403));
}
```

## Check that the rule arrived

Start each condition with a dash. Leave out the dash and the starter stops the app at startup. To let the controller make every decision, leave out `block-condition`. Spring Boot reads an empty YAML list (`[]`) as a blank value, so that also lets every visitor through.

Write `block-conditon` and the starter warns you about the spelling, but the app starts and lets Tor in. Try the third `curl` above again. You should get `access denied`. Or have the app refuse to start without its rule (`Core` is in `io.vpndetection.middleware`):

```java
@Bean
ApplicationRunner gateIsOn(Core<HttpServletRequest> core) {
    return args -> {
        if (!core.isBlocking()) {
            throw new IllegalStateException("vpndetection.block-condition didn't arrive: check its spelling");
        }
    };
}
```

A rule on a field [your plan leaves out](https://docs.vpndetection.io/get-started/plans-and-fields?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) never matches. The starter warns you once, naming the missing field. If the answer names the VPN without saying how sure we are, a rule on `vpn: { confidence: high }` gets a warning about `vpn.confidence`. On a test server, set `on-missing-field: throw` to see a 500 on each request that hits the gap.

## Only on the routes that matter

`skip-paths: ["/actuator/**", "/static/**"]` leaves paths out. They are matched against the whole path, so with a context path write `/app/static/**`. It's the path your server routes on, decoded, and a URL that could be read as another path, such as `/static/../signup`, is never skipped. To name the routes you want instead, register the filter yourself, with servlet patterns:

```java
@Bean
FilterRegistrationBean<VPNDetectionFilter> vpndetectionFilterRegistration(VPNDetectionFilter filter) {
    FilterRegistrationBean<VPNDetectionFilter> gate = new FilterRegistrationBean<>(filter);
    gate.addUrlPatterns("/listings/*", "/messages/*");
    return gate;
}
```

This one runs after Spring Security, so requests Security turns away cost no lookup. The catch is `/login`: Security's own login form is answered before this filter's turn, and a pattern for it does nothing. The starter's filter runs before Security, and `gate.setOrder(Ordered.HIGHEST_PRECEDENCE + 100)` puts yours in the same place.

## Let Googlebot past your own rule

With `allow-bots: true`, the lookup for a request that calls itself a crawler takes its `User-Agent` along, and a crawler whose address bears it out passes your condition. Somebody pretending to be Googlebot is refused like anyone else. This takes a [plan that answers the verdict](https://vpndetection.io/pricing?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot). On a plan that answers `is_hosting` and not the verdict, a rule on `is_hosting` refuses the real Googlebot too, and the log says why, once.

## When the lookup fails

The request goes through, `result()` is empty and `error()` says why. `fail-closed: true` refuses instead, which fits an admin page and little else. Private addresses need no lookup, so it won't lock you out of your own machine.

The starter warns at startup if you forgot the key. A rejected key, a used-up quota or a `404` from the lookup goes in the log as an error. For a `404`, check the base URL. A network failure, a server error or a rate limit gets a warning. Each group gets at most one line a minute. To log every failed lookup yourself:

```java
VPNDetectionFilter.lookup(request).flatMap(Lookup::error)
        .ifPresent(e -> log.warn("visitor not checked: {}", e.kind()));
```

What to do without an answer changes with the moment, and [the go-live checklist](https://docs.vpndetection.io/get-started/production?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) goes through them.

## What it costs a request

A visitor who is new to your app waits for one lookup, 2.5 seconds at the most and never retried. The answer is kept for an hour, so a page and its forty images are one lookup, and a forward or an error page doesn't ask again. If your quota can't keep up with your visitors, [look addresses up in a file](https://docs.vpndetection.io/get-started/api-or-database?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot) instead.

## Properties

All under `vpndetection`. Leave one out rather than empty.

| Property | Default | What it sets |
| --- | --- | --- |
| `api-key` | none | your key |
| `block-condition` | none | whom to refuse |
| `client-ip-header` | none | a header to read the address from |
| `skip-paths` | none | paths with no lookup, as Ant patterns |
| `allow-bots` | `false` | spare crawlers the lookup confirms |
| `fail-closed` | `false` | refuse when a lookup fails |
| `on-missing-field` | `warn` | or `throw`, or `ignore`, for a field your plan leaves out |
| `timeout` | `2500ms` | how long a request may wait for its lookup |
| `retries` | `0` | tries after a failed one |
| `base-url` | our API | a stand-in for it, in your tests |
| `enabled` | `true` | `false` takes the filter out |

If the rest of your app looks addresses up as well, let both use one `VPNDetection` client and its cache. That takes a `Core` bean of your own, which stands in for every property but `enabled` (`Options` comes from the same package):

```java
@Bean
Core<HttpServletRequest> vpndetectionCore(VPNDetection client) {
    var options = new Options<HttpServletRequest>().client(client).blockCondition(Map.of("is_tor", true));
    return new Core<>(options, HttpServletRequest::getRemoteAddr);
}
```

A flag your plan doesn't answer is an empty `Optional`, which is not a "no". [More on missing fields](https://docs.vpndetection.io/get-started/plans-and-fields?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot#a-missing-field-is-not-false).

## Other Libraries

There are official VPNDetection client libraries available for many languages including PHP, Python, Go, Java, Ruby, and many popular frameworks such as Django, Rails, and Laravel. See our GitHub at https://github.com/vpndetection-io for more.

## About VPNDetection

VPN Detection API: Accurate anonymity detection identifying VPNs, residential proxies, hosting servers, Tor nodes, CDNs, relays and more.

[<picture><source media="(prefers-color-scheme: dark)" srcset="https://s3.vpndetection.io/vpndetection-public/brand/logo-dark.svg"><img src="https://s3.vpndetection.io/vpndetection-public/brand/logo.svg" alt="VPNDetection" height="40"/></picture>](https://vpndetection.io/?utm_source=readme&utm_medium=referral&utm_campaign=sdk-java-spring-boot)

## License

This project is licensed under the [MIT License](LICENSE).
