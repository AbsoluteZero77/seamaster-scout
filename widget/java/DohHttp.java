package com.matthew.seamasterscout;

import java.net.InetAddress;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.dnsoverhttps.DnsOverHttps;

// Downloads a file using a public name lookup (DNS over HTTPS), for when the phone's own lookup fails.
public class DohHttp {
    private static final OkHttpClient[] CLIENTS = new OkHttpClient[2];

    static synchronized OkHttpClient client(int n) throws Exception {
        if (CLIENTS[n] == null) {
            OkHttpClient bootstrap = new OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build();
            DnsOverHttps doh;
            if (n == 0) {
                doh = new DnsOverHttps.Builder()
                        .client(bootstrap)
                        .url(HttpUrl.get("https://dns.google/dns-query"))
                        .bootstrapDnsHosts(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("8.8.4.4"))
                        .build();
            } else {
                doh = new DnsOverHttps.Builder()
                        .client(bootstrap)
                        .url(HttpUrl.get("https://cloudflare-dns.com/dns-query"))
                        .bootstrapDnsHosts(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("1.0.0.1"))
                        .build();
            }
            CLIENTS[n] = bootstrap.newBuilder().dns(doh).followRedirects(true).followSslRedirects(true).build();
        }
        return CLIENTS[n];
    }

    static byte[] bytes(String url, String referer) {
        for (int n = 0; n < 2; n++) {
            try {
                Request.Builder rb = new Request.Builder()
                        .url(url)
                        .header("User-Agent", WidgetCore.UA)
                        .header("Accept", "image/webp,image/*,*/*;q=0.8");
                if (referer != null && referer.length() > 0) {
                    rb.header("Referer", referer);
                }
                Response r = client(n).newCall(rb.build()).execute();
                try {
                    if (r.code() == 200 && r.body() != null) {
                        return r.body().bytes();
                    }
                    WidgetCore.lastErr = "HTTP " + r.code();
                } finally {
                    r.close();
                }
            } catch (Exception e) {
                WidgetCore.lastErr = "DoH " + e.getClass().getSimpleName();
            }
        }
        return null;
    }
}
