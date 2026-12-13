"""Regression tests for scripts/validate.py. Standard library only.

Run from the skill folder:
    python3 -m unittest discover -s scripts -p "test_*.py" -v
"""
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import validate  # noqa: E402

VALID_DOC = """<bloK_Execution run_id="test-01" sprint="1" grammar_version="1.0">
  <Agent symbol="@POOL_TECH" version="1.0.0">
    <Role>Pool technician</Role>
    <Soul>Checklists only.</Soul>
    <Directives>
      <Rule>Follow the checklist.</Rule>
    </Directives>
    <Forbidden>
      <Rule>No guessing.</Rule>
    </Forbidden>
  </Agent>
  <TravelingContext handoff_count="0" max_tokens="8000" used_tokens="10">
    <ContextEntry artifact_key="assets/source-master-prompt-generator.txt" source="@POOL_TECH" priority="NORMAL" collapsed="true">
      <Summary>Source note.</Summary>
    </ContextEntry>
  </TravelingContext>
  <InputPayload>
    <Bindings>
      <Require>this.request.topic</Require>
    </Bindings>
  </InputPayload>
  <Directive>Make a checklist for {{this.request.topic}}.</Directive>
  <OutputContract schema_name="test.pool_checklist.v1">{"$id":"test/pool_checklist.v1.schema.json","$schema":"https://json-schema.org/draft/2020-12/schema","description":"Test schema.","properties":{},"title":"Test pool checklist v1","type":"object"}</OutputContract>
</bloK_Execution>
"""


class TestRender(unittest.TestCase):
    def test_backslash_group_reference_is_literal(self):
        # L1 regression: a binding value containing \1 must not crash
        # re.sub and must be inserted literally.
        rendered = validate.render_placeholders(
            "Topic: {{this.request.topic}}.",
            {"request": {"topic": "fix \\1 and \\g<0> now"}})
        self.assertEqual(rendered, "Topic: fix \\1 and \\g<0> now.")


class TestValidateDocument(unittest.TestCase):
    def _write(self, directory, name, text):
        path = Path(directory) / name
        path.write_text(text, encoding="utf-8")
        return path

    def test_wrong_child_order_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            doc = self._write(tmp, "bad.blok.xml", VALID_DOC)
            tree = ET.fromstring(VALID_DOC)
            children = list(tree)
            # Swap Directive and OutputContract: OutputContract first.
            tree.remove(children[3])
            tree.remove(children[4])
            tree.append(children[4])
            tree.append(children[3])
            doc.write_text(ET.tostring(tree, encoding="unicode"), encoding="utf-8")
            self.assertEqual(validate.main([str(doc)]), 1)

    def test_missing_output_contract_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            tree = ET.fromstring(VALID_DOC)
            tree.remove(tree.find("OutputContract"))
            doc = self._write(tmp, "nocontract.blok.xml",
                              ET.tostring(tree, encoding="unicode"))
            self.assertEqual(validate.main([str(doc)]), 1)

    def test_contract_mismatch_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            schema = {
                "$id": "test/pool_checklist.v1.schema.json",
                "$schema": "https://json-schema.org/draft/2020-12/schema",
                "description": "Different text, so the contract must not match.",
                "properties": {},
                "title": "Test pool checklist v1",
                "type": "object",
            }
            schema_path = self._write(
                tmp, "pool_checklist.v1.schema.json",
                __import__("json").dumps(schema))
            doc = self._write(tmp, "doc.blok.xml", VALID_DOC)
            self.assertEqual(validate.main([str(doc), str(schema_path)]), 1)


if __name__ == "__main__":
    unittest.main()
