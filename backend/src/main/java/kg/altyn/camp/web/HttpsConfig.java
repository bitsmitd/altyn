package kg.altyn.camp.web;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.File;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Второй вход по HTTPS с локальным сертификатом.
 * Браузер даёт микрофон только защищённой странице, поэтому запись голоса с телефона по сети работает через этот вход.
 * Сертификат система выпускает сама при первом запуске, интернет для этого не нужен.
 * Если выпустить его не удалось, обычный вход по HTTP продолжает работать.
 */
@Configuration
public class HttpsConfig {
    private static final Logger log = LoggerFactory.getLogger(HttpsConfig.class);
    private static final String PASSWORD = "altyn-local";

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> httpsConnector(
            @Value("${app.https-port:8443}") int port, @Value("${app.https-hosts:}") String extraHosts) {
        return factory -> {
            if (port <= 0) return;
            try {
                File store = keystore(extraHosts);
                Connector c = new Connector("org.apache.coyote.http11.Http11NioProtocol");
                c.setPort(port); c.setScheme("https"); c.setSecure(true);
                Http11NioProtocol p = (Http11NioProtocol) c.getProtocolHandler();
                p.setSSLEnabled(true);
                SSLHostConfig host = new SSLHostConfig();
                SSLHostConfigCertificate cert = new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.RSA);
                cert.setCertificateKeystoreFile(store.getAbsolutePath());
                cert.setCertificateKeystorePassword(PASSWORD);
                cert.setCertificateKeystoreType("PKCS12");
                cert.setCertificateKeyAlias("altyn");
                host.addCertificate(cert);
                c.addSslHostConfig(host);
                factory.addAdditionalTomcatConnectors(c);
                log.info("Защищённый вход включён: https://<адрес-компьютера>:{}", port);
            } catch (Exception e) {
                log.warn("Защищённый вход (HTTPS) не включён: {}. Система работает по HTTP.", e.getMessage());
            }
        };
    }

    private static File keystore(String extraHosts) throws Exception {
        File store = new File(System.getProperty("java.io.tmpdir"), "altyn-local.p12");
        if (store.exists()) store.delete();
        Set<String> san = new LinkedHashSet<>(List.of("dns:localhost", "ip:127.0.0.1"));
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
            for (InetAddress a : Collections.list(ni.getInetAddresses()))
                if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) san.add("ip:" + a.getHostAddress());
        for (String h : extraHosts.split(",")) {
            String x = h.trim();
            if (!x.isEmpty()) san.add((x.matches("[0-9.]+") ? "ip:" : "dns:") + x);
        }
        String keytool = new File(System.getProperty("java.home"), "bin/keytool").getPath();
        Process pr = new ProcessBuilder(keytool, "-genkeypair", "-alias", "altyn", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "825", "-storetype", "PKCS12", "-keystore", store.getAbsolutePath(), "-storepass", PASSWORD,
                "-dname", "CN=Altyn Camp Local", "-ext", "san=" + String.join(",", san))
                .redirectErrorStream(true).start();
        String out = new String(pr.getInputStream().readAllBytes());
        if (!pr.waitFor(30, TimeUnit.SECONDS) || pr.exitValue() != 0 || !store.exists())
            throw new IllegalStateException("не удалось выпустить сертификат: " + out.trim());
        return store;
    }
}
