package fr.claudegateway.runner.video.render;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import fr.claudegateway.runner.update.UpdateVerifier;

/** Un portail local qui sert le paquet navigateur, manifeste signé compris (F-307 / SF-307-02). */
final class BrowserPortalFixture implements AutoCloseable {

    private final HttpServer server;
    private final KeyPair keys;
    private final byte[] bundle;
    private final AtomicInteger downloads = new AtomicInteger();
    private volatile byte[] manifest;
    private volatile String signature;

    BrowserPortalFixture() throws Exception {
        keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        bundle = new TarFixtures()
                .file("bundle.json", "{\"kind\":\"video-browser\",\"version\":\"" + ChromeHeadlessBundle.VERSION
                        + "\",\"platform\":\"linux-x64\"}")
                .executable("chrome-headless-shell", "#!/bin/sh\nexit 0\n")
                .executable("browser/chrome-headless-shell", "")
                .file("fonts.conf", "<fontconfig/>")
                .file("lib/libnss3.so", "")
                .tarGz();
        publish(ChromeHeadlessBundle.CHROME_VERSION);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "/api" + VideoToolchainBundle.ROUTE + ChromeHeadlessBundle.VERSION;
        server.createContext(base + "/manifest", ex -> respond(ex, manifest));
        server.createContext(base + "/signature", ex -> respond(ex, signature.getBytes(StandardCharsets.US_ASCII)));
        server.createContext(base + "/linux-x64", ex -> {
            downloads.incrementAndGet();
            respond(ex, bundle);
        });
        server.start();
    }

    void publish(String chrome) throws Exception {
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bundle));
        manifest = ("{\"kind\":\"video-browser\",\"version\":\"" + ChromeHeadlessBundle.VERSION + "\",\"chrome\":\""
                + chrome + "\",\"bundles\":{\"linux-x64\":{\"sha256\":\"" + sha256 + "\",\"size\":" + bundle.length
                + "}}}").getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update(manifest);
        signature = Base64.getEncoder().encodeToString(signer.sign());
    }

    void breakSignature() {
        signature = Base64.getEncoder().encodeToString(new byte[64]);
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api";
    }

    BiPredicate<byte[], String> signatureCheck() {
        return new UpdateVerifier(keys.getPublic())::signatureValid;
    }

    int downloads() {
        return downloads.get();
    }

    private static void respond(HttpExchange ex, byte[] body) throws IOException {
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
