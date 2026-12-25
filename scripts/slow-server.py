"""For SlowLineTest: whoever connects says how many kilobytes a second it wants, and gets them."""
import socketserver, time


class Slow(socketserver.StreamRequestHandler):
    def handle(self):
        part = b"\0" * (int(self.rfile.readline()) * 1000 // 50)
        start, n = time.monotonic(), 0
        try:
            while n < 50 * 60:
                self.wfile.write(part)
                n += 1
                time.sleep(max(0, start + n / 50 - time.monotonic()))
        except OSError:
            pass


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = daemon_threads = True


Server(("127.0.0.1", 8099), Slow).serve_forever()
