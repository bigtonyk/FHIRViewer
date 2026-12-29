package com.spiraleyes.fhirviewer.server.rest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.spiraleyes.fhirviewer.server.RequestHeaders;
import com.spiraleyes.fhirviewer.server.ServerAuthentication;
import com.spiraleyes.fhirviewer.server.ServerOperationException;
import com.spiraleyes.fhirviewer.server.ServerSession;

/**
 * The project's {@link RestClient}: the JDK HTTP client, wrapped so that callers never
 * see a {@link HttpClient}.
 *
 * <p>The JDK client is used rather than a new third-party one because it is already part
 * of the build — {@code service.PackageRegistryService} uses it for the package registry —
 * and because it exposes every verb, arbitrary headers, per-request timeouts and the
 * response status and headers, which is exactly what a vendor-agnostic REST layer needs.
 * It leaves TLS certificate validation on by default, and nothing here changes that.
 *
 * <p>The FHIR-specific client already in the project is untouched and still used for
 * standard FHIR operations. This one exists for the generic and vendor paths, where a
 * response is arbitrary JSON, XML or text rather than a typed resource.
 *
 * <p><b>Authentication.</b> The client applies whatever headers the session's
 * {@link ServerAuthentication} contributes to every request, so a plugin never has to
 * build an {@code Authorization} value itself and a new mechanism needs no change
 * here. {@link #forSession(ServerSession)} is the normal way to obtain a client: it
 * takes the URL, the timeout and the credentials from the server configuration the
 * application already holds, so there is one connection system rather than two.
 *
 * <p><b>Threading.</b> A client is created on the calling thread and is then safe to share.
 * Requests block, so the caller must not be the JavaFX application thread. The
 * {@code HttpClient}'s own asynchronous work runs on a daemon pool owned by this instance,
 * so the default common pool is neither used nor kept alive by a background thread.
 * {@link #close()} shuts that pool and the client down, so a discarded client releases its
 * selector thread and pooled connections instead of holding them until garbage collection.
 */
public final class JdkHttpRestClient implements RestClient {

    private static final Logger log = LoggerFactory.getLogger(JdkHttpRestClient.class);

    /** Used when the server configuration does not ask for a specific deadline. */
    public static final int DEFAULT_TIMEOUT_MILLIS = 20_000;

    /** How many redirect hops one request may follow before the last answer is returned. */
    private static final int MAX_REDIRECTS = 5;

    /**
     * Request headers that may follow a cross-origin redirect. Every other caller
     * header is dropped, because a vendor mechanism can put a secret in any header
     * name and a fixed list of secret names cannot know them all.
     */
    private static final Set<String> CROSS_ORIGIN_SAFE_HEADERS = Set.of(
            "accept", "accept-language", "accept-encoding", "content-type", "user-agent");

    /** Largest response body this client will read, enforced while streaming. */
    public static final long MAX_RESPONSE_BYTES = 32L * 1024 * 1024;

    private final String baseUrl;
    /**
     * The vendor's administration API, or {@code null} when the FHIR root serves it too.
     *
     * <p>Held beside the base URL rather than merged into it, so the choice is made per
     * request from {@link RestRequest#isAdministration()} and a server with no separate
     * origin behaves exactly as it did before this existed.</p>
     */
    private final String administrationBaseUrl;
    private final Duration timeout;
    private final HttpClient httpClient;
    /**
     * Whether {@link #httpClient} was built here, and must therefore be closed here.
     *
     * <p>A client handed in through a constructor seam belongs to whoever passed it — a test
     * stub, or a plugin sharing one client between several of these — so shutting it down on
     * this instance's close would pull it out from under its owner.</p>
     */
    private final boolean ownsHttpClient;
    private final RestOutcomeParser outcomeParser;
    private final ExecutorService executor;
    private final RequestHeaders authentication;

    /**
     * A client for a server, using the default deadline.
     *
     * @param baseUrl the server's FHIR base URL
     */
    public JdkHttpRestClient(String baseUrl) {
        this(baseUrl, DEFAULT_TIMEOUT_MILLIS);
    }

    /**
     * A client for a server, honouring the configured timeout.
     *
     * <p>{@code FhirServerConfiguration.timeoutMillis()} was carried but never read before
     * this class existed; a value of zero or less means "no explicit deadline", which is
     * the same rule {@code ServerDefinition} already documents.
     *
     * @param baseUrl       the server's FHIR base URL
     * @param timeoutMillis the deadline for one request, or {@code 0} for the default
     */
    public JdkHttpRestClient(String baseUrl, int timeoutMillis) {
        this(baseUrl, timeoutMillis, RequestHeaders.none());
    }

    /**
     * A client that sends the given authentication headers with every request.
     *
     * @param baseUrl         the server's FHIR base URL
     * @param timeoutMillis   the deadline for one request, or {@code 0} for the default
     * @param authentication  the headers the mechanism contributes; {@code null} means
     *                        anonymous, which is the same as {@link RequestHeaders#none()}
     */
    public JdkHttpRestClient(String baseUrl, int timeoutMillis, RequestHeaders authentication) {
        this(baseUrl, timeoutMillis, authentication, null, new RestOutcomeParser());
    }

    /**
     * A client for a live session: the active server's URL, its configured timeout, and
     * the authentication on the session.
     *
     * <p>This is how a plugin reaches the configured server without inventing a second
     * connection or configuration system. Everything comes from the {@link ServerSession}
     * the application already built — the base URL, {@code timeoutMillis()} and the
     * mechanism's headers — so a client cannot drift from the server definition the user
     * is looking at in the dialog. Nothing from the session's secrets is retained beyond
     * the header value itself, and the base URL is the only thing {@link #baseUrl()}
     * reports, so it can never carry a credential.
     *
     * @throws IllegalArgumentException when the session's server URL is not usable
     */
    public static JdkHttpRestClient forSession(ServerSession session) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(session.server(), "session.server()");
        return new JdkHttpRestClient(
                session.server().baseUrl(),
                session.server().timeoutMillis(),
                headersOf(session.authentication()),
                null,
                new RestOutcomeParser(),
                session.server().administrationBaseUrl());
    }

    /** The authentication's headers, tolerating a session built without one. */
    private static RequestHeaders headersOf(ServerAuthentication authentication) {
        return authentication == null ? RequestHeaders.none() : authentication.requestHeaders();
    }

    /**
     * Which of the two origins a request goes to.
     *
     * <p>An administration request with no configured administration URL falls back to the
     * base URL rather than failing. That is deliberate: Firely's administration API is a
     * branch of the same origin, so its operations are flagged and would otherwise break
     * for every existing server.</p>
     */
    private String baseUrlFor(RestRequest request) {
        return request.isAdministration() && administrationBaseUrl != null
                ? administrationBaseUrl
                : baseUrl;
    }

    /**
     * Trims and validates an optional second origin, or {@code null} when there is none.
     *
     * <p>Validated here as well as in {@code ServerDefinition}, because a plugin may
     * construct a client directly. A blank value means "not set", not an error.</p>
     */
    private static String normalizeOptionalBaseUrl(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        return requireBaseUrl(candidate);
    }

    /**
     * A client with an explicit HTTP client and parser, for tests that need to observe the
     * requests or supply a stub.
     *
     * @param httpClient the client to send with, or {@code null} to build one
     */
    public JdkHttpRestClient(String baseUrl, int timeoutMillis, HttpClient httpClient,
            RestOutcomeParser outcomeParser) {
        this(baseUrl, timeoutMillis, RequestHeaders.none(), httpClient, outcomeParser);
    }

    /**
     * The full seam: authentication, an explicit HTTP client and a parser, for tests that
     * need to observe the requests or supply a stub.
     *
     * @param httpClient the client to send with, or {@code null} to build one
     */
    public JdkHttpRestClient(String baseUrl, int timeoutMillis, RequestHeaders authentication,
            HttpClient httpClient, RestOutcomeParser outcomeParser) {
        this(baseUrl, timeoutMillis, authentication, httpClient, outcomeParser, null);
    }

    /**
     * The seam that also carries the administration API's origin.
     *
     * <p>The five-argument constructor above delegates here with {@code null}, so every
     * existing caller — including the plugin tests and anything outside this package — is
     * unaffected and behaves exactly as before.</p>
     *
     * @param httpClient the client to send with, or {@code null} to build one
     */
    public JdkHttpRestClient(String baseUrl, int timeoutMillis, RequestHeaders authentication,
            HttpClient httpClient, RestOutcomeParser outcomeParser,
            String administrationBaseUrl) {
        this.baseUrl = requireBaseUrl(baseUrl);
        this.administrationBaseUrl = normalizeOptionalBaseUrl(administrationBaseUrl);
        // A value of zero or less means "no explicit deadline", which is the rule
        // ServerDefinition already documents. It is resolved here rather than at each use,
        // so timeout() always reports the deadline that will actually be applied.
        this.timeout = Duration.ofMillis(timeoutMillis > 0 ? timeoutMillis : DEFAULT_TIMEOUT_MILLIS);
        this.authentication = authentication == null ? RequestHeaders.none() : authentication;
        this.outcomeParser = Objects.requireNonNull(outcomeParser, "outcomeParser");
        this.executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fhir-rest-client");
            thread.setDaemon(true);
            return thread;
        });
        this.ownsHttpClient = httpClient == null;
        this.httpClient = ownsHttpClient ? newHttpClient() : httpClient;
    }

    @Override
    public String baseUrl() {
        return baseUrl;
    }

    /** The deadline applied to each request. Never {@code null}. */
    public Duration timeout() {
        return timeout;
    }

    /**
     * The authentication headers this client sends with every request.
     *
     * <p>Exposed so a test, or a plugin building its own diagnostics, can assert what
     * will go on the wire. {@link RequestHeaders#toString()} redacts the values, so
     * printing this is safe.
     */
    public RequestHeaders authentication() {
        return authentication;
    }

    @Override
    public RestResponse get(String path, Map<String, List<String>> queryParameters)
            throws ServerOperationException {
        return execute(RestRequest.builder(RestMethod.GET, path)
                .parameters(queryParameters)
                .build());
    }

    @Override
    public RestResponse post(String path, String body, String contentType)
            throws ServerOperationException {
        return execute(RestRequest.builder(RestMethod.POST, path)
                .body(body).contentType(contentType).build());
    }

    @Override
    public RestResponse put(String path, String body, String contentType)
            throws ServerOperationException {
        return execute(RestRequest.builder(RestMethod.PUT, path)
                .body(body).contentType(contentType).build());
    }

    @Override
    public RestResponse patch(String path, String body, String contentType)
            throws ServerOperationException {
        return execute(RestRequest.builder(RestMethod.PATCH, path)
                .body(body).contentType(contentType).build());
    }

    @Override
    public RestResponse delete(String path) throws ServerOperationException {
        return execute(RestRequest.builder(RestMethod.DELETE, path).build());
    }

    @Override
    public RestResponse execute(RestRequest request) throws ServerOperationException {
        Objects.requireNonNull(request, "request");
        String url = RestUrls.join(baseUrlFor(request), request.path());
        String fullUrl = withQuery(url, request.queryParameters());
        URI base;
        URI current;
        try {
            base = toUri(baseUrl);
            current = toUri(fullUrl);
        } catch (IllegalArgumentException unusable) {
            throw new ServerOperationException(ServerOperationException.Kind.BAD_REQUEST,
                    "The request URL is not valid. Check for spaces or invalid characters.",
                    unusable);
        }
        // Session credentials belong to the server's own origin only. A separate
        // administration URL on another origin does not receive them, and a cross-host
        // redirect cannot carry them away either.
        boolean includeAuthentication = sameOrigin(base, current);
        boolean crossOrigin = false;
        RestMethod method = request.method();
        String body = request.body();
        HttpRequest httpRequest = toHttpRequest(request, current, method, body,
                includeAuthentication, crossOrigin);
        long started = System.currentTimeMillis();
        try {
            HttpResponse<InputStream> response =
                    httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
            int redirects = 0;
            while (isRedirect(response.statusCode()) && redirects < MAX_REDIRECTS) {
                String location = response.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    break;
                }
                URI next;
                try {
                    next = current.resolve(location.trim());
                } catch (IllegalArgumentException unusable) {
                    break;
                }
                if (!isHttp(next)) {
                    break;
                }
                // Never follow an HTTPS-to-HTTP downgrade.
                if ("https".equalsIgnoreCase(current.getScheme())
                        && "http".equalsIgnoreCase(next.getScheme())) {
                    break;
                }
                if (!sameOrigin(current, next)) {
                    // A request with a body can carry a secret or patient data. Never resend it
                    // to another origin: stop here and return the redirect answer instead.
                    if (method != RestMethod.GET || body != null) {
                        break;
                    }
                    // A redirect to another origin must not receive credentials.
                    includeAuthentication = false;
                    crossOrigin = true;
                }
                if (response.statusCode() == 303
                        || ((response.statusCode() == 301 || response.statusCode() == 302)
                                && method == RestMethod.POST)) {
                    // 303, and 301/302 on POST, turn into a bodyless GET.
                    method = RestMethod.GET;
                    body = null;
                }
                response.body().close();
                current = next;
                httpRequest = toHttpRequest(request, current, method, body,
                        includeAuthentication, crossOrigin);
                response = httpClient.send(httpRequest,
                        HttpResponse.BodyHandlers.ofInputStream());
                redirects++;
            }
            return toRestResponse(request, response, started);
        } catch (InterruptedException interrupted) {
            // Restore the flag: swallowing it would leave the caller's thread believing it
            // was never cancelled, and the dialog that started it would wait forever.
            Thread.currentThread().interrupt();
            throw RestFailures.transportFailure(describe(request),
                    RestFailures.RestFailure.TIMEOUT, fullUrl, interrupted);
        } catch (ResponseTooLargeException tooLarge) {
            log.info("rest request failed {} kind=RESPONSE_TOO_LARGE elapsedMs={}", request,
                    System.currentTimeMillis() - started);
            throw new ServerOperationException(ServerOperationException.Kind.SERVER_ERROR,
                    describe(request) + ": the server's answer is larger than "
                            + (MAX_RESPONSE_BYTES / (1024 * 1024)) + " MB.");
        } catch (Exception failure) {
            RestFailures.RestFailure kind = RestFailures.failureOf(failure);
            log.info("rest request failed {} kind={} elapsedMs={}", request, kind,
                    System.currentTimeMillis() - started);
            throw RestFailures.transportFailure(describe(request), kind, fullUrl, failure);
        }
    }

    @Override
    public void close() {
        // Since Java 21 the JDK client listens on its own selector thread and owns a
        // connection pool, neither of which the executor below governs: shutting the
        // executor down alone left both alive until GC, once per client the plugin layer
        // created. Only a client built here is shut down here; a supplied one is not ours.
        if (ownsHttpClient) {
            httpClient.shutdown();
        }
        executor.shutdown();
        try {
            if (ownsHttpClient && !httpClient.awaitTermination(Duration.ofSeconds(2))) {
                httpClient.shutdownNow();
            }
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (ownsHttpClient) {
                httpClient.shutdownNow();
            }
            executor.shutdownNow();
        }
    }


    /**
     * A client with ordinary defaults: redirects followed within the same scheme, and the
     * platform's default TLS settings.
     *
     * <p>No {@code SSLContext} is installed, so certificate and hostname validation stay
     * exactly as the platform provides them. The connect timeout matches the request
     * timeout, because there is nothing useful to wait for beyond it.
     */
    private HttpClient newHttpClient() {
        // Redirects are followed by execute(), not by the JDK client, because each hop
        // must be checked for a change of origin before any credential header is applied.
        // The JDK client does not strip Authorization on a cross-host redirect.
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(timeout)
                .executor(executor)
                .build();
    }

    /**
     * Builds the JDK request, carrying the deadline, the headers and the body.
     *
     * <p>The client's authentication headers are applied first and a header the caller
     * set on the request is applied after, so a per-request value always wins. That
     * ordering matters: a caller overriding {@code Authorization} for one call — to try
     * a different identity, or to send none at all against a public endpoint — must not
     * be silently overruled by the session's credentials.
     */
    private HttpRequest toHttpRequest(RestRequest request, URI uri, RestMethod method,
            String body, boolean includeAuthentication, boolean crossOrigin) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(timeout);
        if (includeAuthentication) {
            authentication.asMap().forEach((name, values) ->
                    values.forEach(value -> builder.header(name, value)));
        }
        request.headers().asMap().forEach((name, values) -> {
            if (crossOrigin
                    && !CROSS_ORIGIN_SAFE_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                return;
            }
            // setHeader once to clear whatever the client applied under this name, then
            // add: a repeated request header such as several Link values must survive.
            for (int i = 0; i < values.size(); i++) {
                if (i == 0) {
                    builder.setHeader(name, values.get(0));
                } else {
                    builder.header(name, values.get(i));
                }
            }
        });
        HttpRequest.BodyPublisher publisher = body != null
                ? HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)
                : HttpRequest.BodyPublishers.noBody();
        return builder.method(method.name(), publisher).build();
    }

    /** True for the HTTP status codes this client follows. */
    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303
                || status == 307 || status == 308;
    }

    /** True when the URI is an http or https URL with a host. */
    private static boolean isHttp(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getHost().isBlank()) {
            return false;
        }
        String scheme = uri.getScheme();
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    /**
     * True when two URLs share a scheme, host and effective port.
     *
     * <p>This is the boundary across which credentials never travel: a different port is
     * a different origin, and so is a different host or scheme.</p>
     */
    private static boolean sameOrigin(URI one, URI two) {
        if (!isHttp(one) || !isHttp(two)) {
            return false;
        }
        return one.getScheme().equalsIgnoreCase(two.getScheme())
                && one.getHost().equalsIgnoreCase(two.getHost())
                && effectivePort(one) == effectivePort(two);
    }

    /** The port, with the scheme default filled in when the URL omits one. */
    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /**
     * Turns the JDK response into a {@link RestResponse}, parsing the
     * {@code OperationOutcome} when there is one so the server's explanation survives.
     */
    private RestResponse toRestResponse(RestRequest request, HttpResponse<InputStream> response,
            long started) throws IOException {
        String body;
        try (InputStream in = response.body()) {
            body = readBodyCapped(in);
        }
        List<RestOperationOutcome> issues = outcomeParser.parse(body);
        log.info("rest {} -> HTTP {} issues={} elapsedMs={}", request, response.statusCode(),
                issues.size(), System.currentTimeMillis() - started);
        return RestResponse.of(response.statusCode(), RestHeaders.of(response.headers().map()),
                body, issues);
    }

    /** Reads a response body up to {\@link #MAX_RESPONSE_BYTES}, stopping as soon as it exceeds it. */
    private static String readBodyCapped(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > MAX_RESPONSE_BYTES) {
                throw new ResponseTooLargeException();
            }
            out.write(buffer, 0, read);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /** Signals a response that grew past the size cap while it was being read. */
    private static final class ResponseTooLargeException extends IOException {
    }

    /**
     * Appends the query parameters, percent-encoding both halves of each pair.
     *
     * <p>Encoding is not optional here: a search value is routinely a patient's name, and an
     * unencoded space or {@code &} would silently split one parameter into two.
     */
    private String withQuery(String url, Map<String, List<String>> parameters) {
        if (parameters == null || parameters.isEmpty()) {
            return url;
        }
        StringBuilder query = new StringBuilder();
        parameters.forEach((name, values) -> {
            if (values == null) {
                return;
            }
            values.forEach(value -> {
                if (query.length() > 0) {
                    query.append('&');
                }
                query.append(encode(name)).append('=').append(encode(value));
            });
        });
        if (query.isEmpty()) {
            return url;
        }
        return url + (url.indexOf('?') >= 0 ? "&" : "?") + query;
    }

    /** Percent-encodes one query name or value for use in a query string. */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static URI toUri(String url) {
        try {
            return new URI(url);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Not a usable request URL: " + url, e);
        }
    }

    /**
     * How a request is named in a failure message.
     *
     * <p>The verb and the path, with no query, no body and no headers: a failure message
     * reaches a dialog and a log, and both must stay free of patient data and credentials.
     */
    private static String describe(RestRequest request) {
        return request.method() + " " + RestRequest.pathWithoutQuery(request.path());
    }

    private static String requireBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("A base URL is required.");
        }
        String trimmed = baseUrl.trim();
        if (!RestUrls.isAbsolute(trimmed)) {
            throw new IllegalArgumentException("A base URL must be an http or https URL.");
        }
        if (com.spiraleyes.fhirviewer.server.TransportSecurity.hasEmbeddedCredentials(trimmed)) {
            throw new IllegalArgumentException(
                    "A base URL must not contain a user name or password.");
        }
        return trimmed;
    }

}
