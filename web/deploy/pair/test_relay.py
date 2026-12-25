"""python3 web/deploy/pair/test_relay.py"""
import http.client
import threading
import unittest
from http.server import ThreadingHTTPServer

import relay

NAME, ORIGIN = "A" * 22, "https://app.example"


class RelayTest(unittest.TestCase):
    def setUp(self):
        self.now = 0.0
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), relay.handler(relay.Sessions(lambda: self.now), ORIGIN))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def call(self, method, name=NAME, body=None, headers=None, path=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        connection.request(method, path or f"/pair/v1/{name}", body, headers or {})
        response = connection.getresponse()
        result = response.status, response.read()
        connection.close()
        return result

    def test_one_message_is_handed_over_once(self):
        self.assertEqual(self.call("PUT", body=b"early")[0], 404)
        self.assertEqual(self.call("POST", headers={"Origin": ORIGIN})[0], 201)
        self.assertEqual(self.call("POST")[0], 409)
        self.assertEqual(self.call("GET")[0], 204)
        self.assertEqual(self.call("PUT", body=b"sealed")[0], 204)
        self.assertEqual(self.call("PUT", body=b"second")[0], 409)
        self.assertEqual(self.call("GET"), (200, b"sealed"))
        self.assertEqual(self.call("GET")[0], 404)
        self.assertEqual(self.call("PUT", body=b"late")[0], 404)

    def test_sessions_expire_and_can_be_closed(self):
        self.call("POST")
        self.call("PUT", body=b"sealed")
        self.now = relay.LIFETIME
        self.assertEqual(self.call("GET")[0], 404)
        self.call("POST")
        self.assertEqual(self.call("DELETE")[0], 204)
        self.assertEqual(self.call("PUT", body=b"sealed")[0], 404)

    def test_limits(self):
        self.call("POST")
        self.assertEqual(self.call("PUT", body=b"x" * (relay.MAX_MESSAGE + 1))[0], 413)
        self.assertEqual(self.call("PUT", body=b"")[0], 411)
        self.assertEqual(self.call("GET", headers={"Origin": "https://evil.example"})[0], 403)
        for path in ("/", "/pair/v1/short", f"/pair/v1/{NAME}/x", f"/pair/v1/{NAME}?x"):
            self.assertEqual(self.call("GET", path=path)[0], 404)
        sessions = relay.Sessions(lambda: self.now)
        for index in range(relay.MAX_SESSIONS):
            self.assertEqual(sessions.open(str(index)), 201)
        self.assertEqual(sessions.open("more"), 503)
        self.now = relay.LIFETIME
        self.assertEqual(sessions.open("more"), 201)


if __name__ == "__main__":
    unittest.main()
