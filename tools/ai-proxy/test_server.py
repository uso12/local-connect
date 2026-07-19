import unittest

from server import extract_output_text, validate_draft, validate_request


class GatewayValidationTest(unittest.TestCase):
    def test_accepts_bounded_profile_request(self):
        self.assertEqual(
            validate_request({
                "task": "profile_draft",
                "notes": " climbing ",
                "tone": "warm",
                "output_language": "en",
            }),
            {"notes": "climbing", "tone": "warm", "output_language": "en"},
        )

    def test_rejects_extra_request_data(self):
        with self.assertRaises(ValueError):
            validate_request({
                "task": "profile_draft",
                "notes": "x",
                "tone": "warm",
                "output_language": "en",
                "chat": "secret",
            })

    def test_rejects_unknown_output_language(self):
        with self.assertRaises(ValueError):
            validate_request({
                "task": "profile_draft",
                "notes": "x",
                "tone": "warm",
                "output_language": "notes-decide",
            })

    def test_validates_provider_draft(self):
        value = validate_draft({
            "bio": "Hello",
            "interests": "climbing",
            "work": "",
            "school": "",
            "hometown": "",
            "prompts": [{"key": "simple_pleasures", "answer": "Coffee"}],
        })
        self.assertEqual(value["prompts"][0]["answer"], "Coffee")

    def test_extracts_responses_api_output_text(self):
        self.assertEqual(extract_output_text({
            "status": "completed",
            "output": [{"type": "message", "content": [{"type": "output_text", "text": "{}"}]}],
        }), "{}")

    def test_rejects_empty_provider_draft(self):
        with self.assertRaises(ValueError):
            validate_draft({
                "bio": "",
                "interests": "",
                "work": "",
                "school": "",
                "hometown": "",
                "prompts": [],
            })


if __name__ == "__main__":
    unittest.main()
