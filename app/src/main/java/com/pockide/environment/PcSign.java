package com.pockide.environment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Collections;
import java.util.List;

/**
 * Signs with the apksig library (v1 + v2 + v3). Android 11+ needs v2 for apps with targetSdk 30+.
 * Expects an RSA key in PKCS#8 (.pk8) and an X.509 certificate (.pem).
 */
class PcSign implements PcStep {
    @Override public String name() { return "Sign APK"; }

    @Override
    public void run(PcCtx c) throws PcException {
        try {
            byte[] keyBytes = readAll(new FileInputStream(c.toolchain.signKey()));
            PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
            X509Certificate cert;
            try (InputStream in = new FileInputStream(c.toolchain.signCert())) {
                cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
            }

            Class<?> scbC = PcRef.cls("com.android.apksig.ApkSigner$SignerConfig$Builder", "apksigner jar");
            Class<?> sbC = PcRef.cls("com.android.apksig.ApkSigner$Builder", "apksigner jar");

            Object scb = scbC.getConstructor(String.class, PrivateKey.class, List.class)
                    .newInstance("pocketsyntax", key, Collections.singletonList(cert));
            Object signerConfig = PcRef.call(scb, "build", new Class<?>[0]);

            Object sb = sbC.getConstructor(List.class).newInstance(Collections.singletonList(signerConfig));
            PcRef.call(sb, "setInputApk", new Class<?>[]{File.class}, c.unsignedApk);
            PcRef.call(sb, "setOutputApk", new Class<?>[]{File.class}, c.signedApk);
            PcRef.call(sb, "setMinSdkVersion", new Class<?>[]{int.class}, c.project.minSdk);
            PcRef.call(sb, "setV1SigningEnabled", new Class<?>[]{boolean.class}, true);
            PcRef.call(sb, "setV2SigningEnabled", new Class<?>[]{boolean.class}, true);
            PcRef.call(sb, "setV3SigningEnabled", new Class<?>[]{boolean.class}, true);
            c.signedApk.delete();
            Object signer = PcRef.call(sb, "build", new Class<?>[0]);
            PcRef.call(signer, "sign", new Class<?>[0]);
        } catch (PcException e) {
            throw e;
        } catch (Throwable t) {
            throw new PcException("Signing failed: " + PcRef.describe(PcRef.root(t)), t);
        }
        if (!c.signedApk.isFile()) throw new PcException("Signing produced no APK");
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }
}
