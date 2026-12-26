#!/usr/bin/env python3
"""Local server for the Video QA Reviewer Android PWA (binds strictly to 127.0.0.1:8080)."""
import functools
import http.server
import os
import socketserver

PORT = 8080
HOST = "127.0.0.1"
WEB_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "pwa")


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()


def main():
    handler = functools.partial(QuietHandler, directory=WEB_DIR)
    socketserver.TCPServer.allow_reuse_address = True
    with socketserver.TCPServer((HOST, PORT), handler) as httpd:
        print(f"Video QA Reviewer PWA running at: http://{HOST}:{PORT}")
        print("Open this URL in Chrome on Android and tap 'Add to Home screen' / 'Install app'.")
        print("Press Ctrl+C to stop.")
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print("\nServer stopped.")


if __name__ == "__main__":
    main()
