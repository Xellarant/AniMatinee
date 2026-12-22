import email.message
import json
import unittest

import anilist_network


class AniListNetworkTest(unittest.TestCase):
    def test_uses_current_production_query_without_kotlin_interpolation(self):
        body, agent = anilist_network.production_request()
        request = json.loads(body)
        self.assertEqual(request["variables"], {"id": 205896})
        self.assertIn("Media(id: $id, type: ANIME)", request["query"])
        self.assertNotIn("${", request["query"])
        self.assertEqual(agent, "AniMatinee-AniWave/1.0 (CloudStream)")

    def test_denial_classification_does_not_retain_body_or_sensitive_headers(self):
        headers = email.message.Message()
        headers["Content-Type"] = "text/html; charset=utf-8"
        headers["Server"] = "cloudflare"
        headers["Set-Cookie"] = "private-cookie-value"
        headers["X-Mitmproxy-Blocked-Reason"] = "ROBOTS_DENIED"
        report = anilist_network.summarize(403, headers, b"<title>Access denied</title>secret-body-value")
        serialized = json.dumps(report)
        self.assertEqual(report["managed_proxy_reason"], "ROBOTS_DENIED")
        self.assertEqual(report["body_markers"], ["access_denied"])
        self.assertEqual(report["server_kind"], "cloudflare")
        self.assertNotIn("private-cookie-value", serialized)
        self.assertNotIn("secret-body-value", serialized)

    def test_success_checks_identity_and_reports_only_description_length(self):
        headers = email.message.Message()
        headers["Content-Type"] = "application/json"
        body = json.dumps({"data": {"Media": {"id": 205896, "description": "private description"}}}).encode()
        report = anilist_network.summarize(200, headers, body)
        self.assertTrue(report["matching_media_id"])
        self.assertEqual(report["description_characters"], 19)
        self.assertNotIn("private description", json.dumps(report))
        body = json.dumps({"data": {"Media": {"id": "205896"}}}).encode()
        self.assertFalse(anilist_network.summarize(200, headers, body)["matching_media_id"])


if __name__ == "__main__":
    unittest.main()
