package org.chs.camlauncher.backend.auth.microsoft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.auth.AuthError;
import org.chs.camlauncher.backend.auth.AuthHttpClient;
import org.chs.camlauncher.backend.auth.UuidCodec;
import org.chs.camlauncher.backend.error.BackendException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 微软设备码登录与 Xbox/Minecraft Services 换取流程。
 *
 * <p>只实现启动游戏所需的设备码、刷新令牌、Xbox Live、XSTS、Minecraft
 * access token、许可证和 profile 查询。网络请求全部使用 JDK HttpClient。</p>
 */
public final class MicrosoftAuthService {
    public static final String CLIENT_ID_PROPERTY = "caml.microsoft.clientId";
    public static final String CLIENT_ID_ENV = "CAML_MICROSOFT_CLIENT_ID";

    private static final Logger LOGGER = LogManager.getLogger(MicrosoftAuthService.class);
    private static final String SCOPE = "XboxLive.signin offline_access";
    private static final String CLIENT_ID_RESOURCE = "/caml.properties";
    private static final long MAX_LOGIN_WAIT_MILLIS = Duration.ofMinutes(15).toMillis();
    private static final long TOKEN_EXPIRY_MARGIN_MILLIS = Duration.ofHours(1).toMillis();

    private final String clientId;
    private final AuthHttpClient http;
    private final MicrosoftEndpoints endpoints;

    public MicrosoftAuthService() {
        this(configuredClientId(), new AuthHttpClient(), MicrosoftEndpoints.DEFAULT);
    }

    MicrosoftAuthService(String clientId, HttpClient httpClient, MicrosoftEndpoints endpoints) {
        this(clientId, new AuthHttpClient(httpClient), endpoints);
    }

    private MicrosoftAuthService(String clientId, AuthHttpClient http,
                                 MicrosoftEndpoints endpoints) {
        this.clientId = clientId == null ? "" : clientId.trim();
        this.http = Objects.requireNonNull(http, "http");
        this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    }

    private static JsonObject parseObject(String body, String operation) throws BackendException {
        if (body == null || body.isBlank()) {
            throw error(AuthError.MICROSOFT_RESPONSE_INVALID, operation);
        }
        try {
            JsonElement element = JsonParser.parseString(body);
            if (!element.isJsonObject()) {
                throw error(AuthError.MICROSOFT_RESPONSE_INVALID, operation);
            }
            return element.getAsJsonObject();
        } catch (RuntimeException e) {
            throw AuthError.exception(
                    AuthError.of(AuthError.MICROSOFT_RESPONSE_INVALID, operation), e);
        }
    }

    private static String requiredString(JsonObject object, String name, String operation)
            throws BackendException {
        String value = stringValue(object, name);
        if (value == null || value.isBlank()) {
            throw error(AuthError.MICROSOFT_MISSING_FIELD, operation + "." + name);
        }
        return value;
    }

    private static String xuiValue(JsonObject object, String name) {
        JsonElement claims = object.get("DisplayClaims");
        if (claims == null || !claims.isJsonObject()) {
            return "";
        }
        JsonElement xui = claims.getAsJsonObject().get("xui");
        if (xui == null || !xui.isJsonArray() || xui.getAsJsonArray().isEmpty()) {
            return "";
        }
        JsonElement first = xui.getAsJsonArray().get(0);
        return first.isJsonObject() ? stringValue(first.getAsJsonObject(), name) : "";
    }

    private static BackendException xboxError(long xerr) {
        if (xerr == 2148916227L) {
            return error(AuthError.MICROSOFT_XBOX_BANNED);
        }
        if (xerr == 2148916233L) {
            return error(AuthError.MICROSOFT_XBOX_NO_ACCOUNT);
        }
        if (xerr == 2148916235L) {
            return error(AuthError.MICROSOFT_XBOX_REGION);
        }
        if (xerr == 2148916238L) {
            return error(AuthError.MICROSOFT_XBOX_FAMILY);
        }
        return error(AuthError.MICROSOFT_XBOX_UNKNOWN, xerr);
    }

    private static String stringValue(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static int intValue(JsonObject object, String name, int fallback) {
        JsonElement value = object.get(name);
        try {
            return value != null && value.isJsonPrimitive() ? value.getAsInt() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static long longValue(JsonObject object, String name, long fallback) {
        JsonElement value = object.get(name);
        try {
            return value != null && value.isJsonPrimitive() ? value.getAsLong() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static boolean containsIgnoreCase(String value, String expected) {
        return value != null && value.toLowerCase(java.util.Locale.ROOT)
                .contains(expected.toLowerCase(java.util.Locale.ROOT));
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : (second == null ? "" : second);
    }

    private static BackendException error(String code, Object... args) {
        return AuthError.exception(code, args);
    }

    private static String configuredClientId() {
        String property = System.getProperty(CLIENT_ID_PROPERTY);
        if (property != null && !property.isBlank()) {
            return property.trim();
        }
        String environment = System.getenv(CLIENT_ID_ENV);
        if (environment != null && !environment.isBlank()) {
            return environment.trim();
        }
        return bundledClientId();
    }

    private static String bundledClientId() {
        InputStream input = MicrosoftAuthService.class.getResourceAsStream(CLIENT_ID_RESOURCE);
        if (input == null) {
            return "";
        }
        try (InputStream stream = input;
             InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            Properties properties = new Properties();
            properties.load(reader);
            return properties.getProperty(CLIENT_ID_PROPERTY, "").trim();
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * 使用设备码完成一次完整登录。
     */
    public MicrosoftSession login(Consumer<MicrosoftDeviceCode> deviceCodeListener)
            throws IOException, InterruptedException {
        requireClientId();
        JsonObject device = postFormExpectJson(endpoints.deviceCode(), Map.of(
                "client_id", clientId,
                "scope", SCOPE
        ), "Microsoft device code");
        String deviceCode = requiredString(device, "device_code", "Microsoft device code");
        String userCode = requiredString(device, "user_code", "Microsoft device code");
        String verificationUri = firstNonBlank(
                stringValue(device, "verification_uri"),
                stringValue(device, "verification_url"));
        if (verificationUri.isBlank()) {
            throw error(AuthError.MICROSOFT_MISSING_FIELD, "verification_uri");
        }
        int expiresIn = intValue(device, "expires_in", 900);
        int interval = Math.max(0, intValue(device, "interval", 5));

        if (deviceCodeListener != null) {
            deviceCodeListener.accept(new MicrosoftDeviceCode(
                    userCode, verificationUri, expiresIn, interval));
        }

        long deadline = System.currentTimeMillis()
                + Math.min(Math.max(expiresIn, 1) * 1000L, MAX_LOGIN_WAIT_MILLIS);
        long pollInterval = Math.max(0, interval) * 1000L;
        while (true) {
            if (System.currentTimeMillis() >= deadline) {
                throw error(AuthError.MICROSOFT_LOGIN_TIMEOUT);
            }
            if (pollInterval > 0) {
                Thread.sleep(pollInterval);
            }

            HttpResponse<String> response = http.postForm(endpoints.token(), Map.of(
                    "grant_type", "urn:ietf:params:oauth:grant-type:device_code",
                    "client_id", clientId,
                    "device_code", deviceCode
            ));
            JsonObject token = parseObject(response.body(), "Microsoft OAuth");
            String oauthError = stringValue(token, "error");
            if ("authorization_pending".equals(oauthError)) {
                continue;
            }
            if ("slow_down".equals(oauthError)) {
                pollInterval += 5000;
                continue;
            }
            if ("expired_token".equals(oauthError)) {
                throw error(AuthError.MICROSOFT_LOGIN_TIMEOUT);
            }
            if ("authorization_declined".equals(oauthError)
                    || "access_denied".equals(oauthError)) {
                throw error(AuthError.MICROSOFT_LOGIN_DECLINED);
            }
            if (oauthError != null && !oauthError.isBlank()) {
                if ("invalid_grant".equals(oauthError)
                        && containsIgnoreCase(stringValue(token, "error_description"),
                        "AADSTS70000")) {
                    throw error(AuthError.MICROSOFT_WRONG_VERIFY_METHOD);
                }
                throw error(AuthError.MICROSOFT_LOGIN_FAILED, oauthError);
            }
            if (!AuthHttpClient.isSuccess(response.statusCode())) {
                throw error(AuthError.MICROSOFT_REQUEST_FAILED, "Microsoft OAuth",
                        response.statusCode());
            }

            return finishLogin(
                    requiredString(token, "access_token", "Microsoft OAuth"),
                    requiredString(token, "refresh_token", "Microsoft OAuth"));
        }
    }

    /**
     * 使用已有 refresh token 重新获取 Minecraft 会话。
     */
    public MicrosoftSession refresh(String refreshToken) throws IOException, InterruptedException {
        requireClientId();
        if (refreshToken == null || refreshToken.isBlank()) {
            throw error(AuthError.MICROSOFT_LOGIN_EXPIRED);
        }

        HttpResponse<String> response = http.postForm(endpoints.token(), Map.of(
                "client_id", clientId,
                "refresh_token", refreshToken,
                "grant_type", "refresh_token",
                "scope", SCOPE
        ));
        JsonObject token = parseObject(response.body(), "Microsoft OAuth");
        String oauthError = stringValue(token, "error");
        if (oauthError != null && !oauthError.isBlank()) {
            if ("invalid_grant".equals(oauthError)
                    || containsIgnoreCase(stringValue(token, "error_description"), "AADSTS70000")) {
                throw error(AuthError.MICROSOFT_LOGIN_EXPIRED);
            }
            throw error(AuthError.MICROSOFT_LOGIN_FAILED, oauthError);
        }
        if (!AuthHttpClient.isSuccess(response.statusCode())) {
            throw error(AuthError.MICROSOFT_REQUEST_FAILED, "Microsoft OAuth",
                    response.statusCode());
        }

        return finishLogin(
                requiredString(token, "access_token", "Microsoft OAuth"),
                firstNonBlank(stringValue(token, "refresh_token"), refreshToken));
    }

    private MicrosoftSession finishLogin(String microsoftAccessToken, String refreshToken)
            throws IOException, InterruptedException {
        XboxToken xbox = authenticateXbox(microsoftAccessToken);
        String xsts = authorizeXsts(xbox);
        MinecraftToken minecraftToken = loginMinecraft(xbox.uhs(), xsts);
        requireLicense(minecraftToken.accessToken());
        JsonObject profile = fetchProfile(minecraftToken.accessToken());

        String profileIdText = requiredString(profile, "id", "Minecraft profile");
        String profileName = requiredString(profile, "name", "Minecraft profile");
        UUID profileId;
        try {
            profileId = UuidCodec.toUuid(profileIdText);
        } catch (IllegalArgumentException e) {
            throw error(AuthError.MICROSOFT_RESPONSE_INVALID, "Minecraft profile");
        }

        long expiresAt = System.currentTimeMillis()
                + Math.max(0, minecraftToken.expiresIn() * 1000L - TOKEN_EXPIRY_MARGIN_MILLIS);
        LOGGER.info("微软账号登录完成: {}", profileName);
        return new MicrosoftSession(profileName, profileId, minecraftToken.accessToken(),
                refreshToken, expiresAt);
    }

    private XboxToken authenticateXbox(String microsoftAccessToken)
            throws IOException, InterruptedException {
        JsonObject properties = new JsonObject();
        properties.addProperty("AuthMethod", "RPS");
        properties.addProperty("SiteName", "user.auth.xboxlive.com");
        properties.addProperty("RpsTicket", microsoftAccessToken.startsWith("d=")
                ? microsoftAccessToken
                : "d=" + microsoftAccessToken);
        JsonObject request = new JsonObject();
        request.add("Properties", properties);
        request.addProperty("RelyingParty", "http://auth.xboxlive.com");
        request.addProperty("TokenType", "JWT");

        HttpResponse<String> httpResponse = http.postJson(endpoints.xboxUserAuth(), request);
        if (httpResponse.statusCode() == 400) {
            throw error(AuthError.MICROSOFT_WRONG_VERIFY_METHOD);
        }
        if (!AuthHttpClient.isSuccess(httpResponse.statusCode())) {
            throw error(AuthError.MICROSOFT_REQUEST_FAILED, "Xbox Live",
                    httpResponse.statusCode());
        }
        JsonObject response = parseObject(httpResponse.body(), "Xbox Live");
        String token = requiredString(response, "Token", "Xbox Live");
        String uhs = xuiValue(response, "uhs");
        if (uhs.isBlank()) {
            throw error(AuthError.MICROSOFT_MISSING_FIELD, "Xbox UHS");
        }
        return new XboxToken(token, uhs);
    }

    private String authorizeXsts(XboxToken xbox)
            throws IOException, InterruptedException {
        JsonArray userTokens = new JsonArray();
        userTokens.add(xbox.token());
        JsonObject properties = new JsonObject();
        properties.addProperty("SandboxId", "RETAIL");
        properties.add("UserTokens", userTokens);
        JsonObject request = new JsonObject();
        request.add("Properties", properties);
        request.addProperty("RelyingParty", "rp://api.minecraftservices.com/");
        request.addProperty("TokenType", "JWT");

        HttpResponse<String> httpResponse = http.postJson(endpoints.xstsAuthorize(), request);
        JsonObject response = parseObject(httpResponse.body(), "Xbox XSTS");
        long xerr = longValue(response, "XErr", 0);
        if (xerr != 0) {
            throw xboxError(xerr);
        }
        if (!AuthHttpClient.isSuccess(httpResponse.statusCode())) {
            throw error(AuthError.MICROSOFT_REQUEST_FAILED, "Xbox XSTS",
                    httpResponse.statusCode());
        }

        String xstsUhs = xuiValue(response, "uhs");
        if (xstsUhs.isBlank() || !xbox.uhs().equals(xstsUhs)) {
            throw error(AuthError.MICROSOFT_RESPONSE_INVALID, "Xbox XSTS");
        }
        return requiredString(response, "Token", "Xbox XSTS");
    }

    private MinecraftToken loginMinecraft(String uhs, String xsts)
            throws IOException, InterruptedException {
        JsonObject request = new JsonObject();
        request.addProperty("identityToken", "XBL3.0 x=" + uhs + ";" + xsts);
        HttpResponse<String> response = http.postJson(endpoints.minecraftLogin(), request);
        if (!AuthHttpClient.isSuccess(response.statusCode())) {
            String body = response.body() == null ? "" : response.body();
            if (body.contains("ACCOUNT_SUSPENDED")) {
                throw error(AuthError.MICROSOFT_ACCOUNT_SUSPENDED);
            }
            throw switch (response.statusCode()) {
                case 429 -> error(AuthError.MICROSOFT_TOO_MANY_REQUESTS);
                case 403 -> error(AuthError.MICROSOFT_FORBIDDEN);
                case 503 -> error(AuthError.MICROSOFT_SERVICE_UNAVAILABLE);
                default -> error(AuthError.MICROSOFT_REQUEST_FAILED, "Minecraft login",
                        response.statusCode());
            };
        }

        JsonObject json = parseObject(response.body(), "Minecraft login");
        return new MinecraftToken(
                requiredString(json, "access_token", "Minecraft login"),
                Math.max(0, intValue(json, "expires_in", 0)));
    }

    private void requireLicense(String minecraftAccessToken)
            throws IOException, InterruptedException {
        HttpResponse<String> response = http.get(endpoints.entitlements(), minecraftAccessToken);
        if (!AuthHttpClient.isSuccess(response.statusCode())) {
            throw error(AuthError.MICROSOFT_REQUEST_FAILED, "Minecraft entitlements",
                    response.statusCode());
        }
        JsonObject json = parseObject(response.body(), "Minecraft entitlements");
        JsonElement items = json.get("items");
        if (!(items instanceof JsonArray array) || array.isEmpty()) {
            throw error(AuthError.MICROSOFT_NO_LICENSE);
        }
    }

    private JsonObject fetchProfile(String minecraftAccessToken)
            throws IOException, InterruptedException {
        HttpResponse<String> response = http.get(endpoints.profile(), minecraftAccessToken);
        if (response.statusCode() == 404) {
            throw error(AuthError.MICROSOFT_NO_PROFILE);
        }
        if (!AuthHttpClient.isSuccess(response.statusCode())) {
            throw error(AuthError.MICROSOFT_REQUEST_FAILED, "Minecraft profile",
                    response.statusCode());
        }
        return parseObject(response.body(), "Minecraft profile");
    }

    private JsonObject postFormExpectJson(URI uri, Map<String, String> values, String operation)
            throws IOException, InterruptedException {
        HttpResponse<String> response = http.postForm(uri, values);
        if (!AuthHttpClient.isSuccess(response.statusCode())) {
            throw error(AuthError.MICROSOFT_REQUEST_FAILED, operation, response.statusCode());
        }
        return parseObject(response.body(), operation);
    }

    private JsonObject postJsonExpectJson(URI uri, JsonObject body, String operation)
            throws IOException, InterruptedException {
        HttpResponse<String> response = http.postJson(uri, body);
        if (!AuthHttpClient.isSuccess(response.statusCode())) {
            throw error(AuthError.MICROSOFT_REQUEST_FAILED, operation, response.statusCode());
        }
        return parseObject(response.body(), operation);
    }

    private void requireClientId() throws BackendException {
        if (clientId.isBlank()) {
            throw error(AuthError.MICROSOFT_CLIENT_ID_MISSING);
        }
    }

    private record MinecraftToken(String accessToken, int expiresIn) {
    }

    private record XboxToken(String token, String uhs) {
    }

    record MicrosoftEndpoints(
            URI deviceCode,
            URI token,
            URI xboxUserAuth,
            URI xstsAuthorize,
            URI minecraftLogin,
            URI entitlements,
            URI profile
    ) {
        static final MicrosoftEndpoints DEFAULT = new MicrosoftEndpoints(
                URI.create("https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode"),
                URI.create("https://login.microsoftonline.com/consumers/oauth2/v2.0/token"),
                URI.create("https://user.auth.xboxlive.com/user/authenticate"),
                URI.create("https://xsts.auth.xboxlive.com/xsts/authorize"),
                URI.create("https://api.minecraftservices.com/authentication/login_with_xbox"),
                URI.create("https://api.minecraftservices.com/entitlements/mcstore"),
                URI.create("https://api.minecraftservices.com/minecraft/profile")
        );

        MicrosoftEndpoints {
            Objects.requireNonNull(deviceCode, "deviceCode");
            Objects.requireNonNull(token, "token");
            Objects.requireNonNull(xboxUserAuth, "xboxUserAuth");
            Objects.requireNonNull(xstsAuthorize, "xstsAuthorize");
            Objects.requireNonNull(minecraftLogin, "minecraftLogin");
            Objects.requireNonNull(entitlements, "entitlements");
            Objects.requireNonNull(profile, "profile");
        }
    }
}
