package com.omdhote.matching.api;

import com.omdhote.matching.MatchingEngine;

import java.io.IOException;

public final class ApiMain {
    private ApiMain() {
    }

    public static void main(String[] args) throws IOException {
        int requestedPort = args.length == 0 ? 0 : Integer.parseInt(args[0]);
        if (requestedPort < 0 || requestedPort > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }

        MatchingHttpServer server = new MatchingHttpServer(new MatchingEngine(), requestedPort);
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "matching-http-shutdown"));
        System.out.printf("Order matching API listening on http://127.0.0.1:%d%n", server.port());
    }
}
