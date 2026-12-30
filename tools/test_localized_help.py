"""Regression checks for documented controls, independent of any PR locale scope.

These checks establish navigation and known corruption regressions, not fluency.
They intentionally read every resource XML (including default release files).
"""
from pathlib import Path
import re
import unicodedata
import unittest
import xml.etree.ElementTree as ET


RES = Path(__file__).resolve().parents[1] / "Paintroid/src/main/res"
MANUAL = "ui_the_arrow_on_the_left_directly_below_the"
ASSEMBLY = "ui_add_up_to_20_images_with_android_s"
ACTIVE_GALLERY = ("ui_irasutoya_help34", "ui_openclipart_help34", "gallery_description")


def catalogues():
    result = {}
    for directory in sorted(RES.glob("values*")):
        strings = {}
        for path in sorted(directory.glob("*.xml")):
            for node in ET.parse(path).getroot():
                if node.tag == "string":
                    strings[node.get("name")] = "".join(node.itertext())
        result[directory.name] = strings
    return result


def displayed(value):
    value = value.replace(r"\'", "'").replace(r'\"', '"')
    value = re.sub(r"\\u([0-9a-fA-F]{4})", lambda match: chr(int(match[1], 16)), value)
    value = unicodedata.normalize("NFC", value).casefold()
    # Hyphens separate the same words in some Ainu/Hakka help captions. Spaces,
    # quote style and standalone final punctuation are layout, not inflection.
    return re.sub(r'[\s\-‐‑"「」『』«»“”„‟［］]+', "", value)


def caption(value):
    return displayed(value.rstrip(" \t\r\n.,;:!?…。！？；：།༎"))


def resolve_string(rendered, key):
    seen = set()
    while key not in seen:
        seen.add(key)
        value = rendered[key]
        if not value.startswith("@string/"):
            return value
        key = value.removeprefix("@string/")
    raise AssertionError(f"Cyclic string reference: {key}")


def route_pattern(rendered, keys):
    return r"[།༎]*[>→←]".join(re.escape(caption(resolve_string(rendered, key))) for key in keys)


class LocalizedHelpTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.locales = catalogues()

    def test_breton_viewport_fit_has_its_own_caption_and_manual_reference(self):
        br = self.locales["values-b+br"]
        fit = caption(br["ui_fit"])
        self.assertTrue(fit, "Breton viewport Fit has a visible caption")
        self.assertIn(caption("Ar bouton") + fit, displayed(br[MANUAL]))
        self.assertNotEqual(fit, caption(br["ui_fit_image"]))
        self.assertNotEqual(fit, caption(br["ui_fit_selection34"]))
        self.assertIn("steuenn", br["ui_fit_entire_canvas_in_view"])

    def test_mongolian_legacy_assembly_help_preserves_the_image_limit(self):
        # Check the assembly section of this specific legacy resource. The
        # separate assembly manual and limit-error labels cannot satisfy it.
        source = (RES.parent / "java/org/catrobat/paintroid/classic/ImageAssembly.kt").read_text()
        limit = int(re.search(r"const val MAX_IMAGES = (\d+)", source)[1])
        manual = self.locales["values-b+mn+Mong"][MANUAL]
        route = "«ᠹᠠᠶᠢᠯ» > ᠵᠢᠷᠤᠭ ᠨᠡᠶᠢᠯᠡᠭᠦᠯᠬᠦ"
        section = re.split(r"\\n\\n|\n\s*\n", manual.split(route, 1)[1])[0]
        self.assertRegex(section, rf"\b{limit}\s+ᠬᠦᠷᠲᠡᠯᠡᠬᠢ\s+ᠵᠢᠷᠤᠭ\b")

    def test_open_routes_in_the_manual_and_recovery_instructions(self):
        keys = ("ui_menu_file", "ui_load_image")
        for locale, local in self.locales.items():
            rendered = {**self.locales["values"], **local}
            route = route_pattern(rendered, keys)
            for resource in (MANUAL, "ui_recovery_copy_exported_extract_canvas_png_from_the",
                             "ui_recovery_copy_exported_unverified", "ui_recovery_copy_preserved_unverified"):
                if resource in local:
                    with self.subTest(locale=locale, resource=resource):
                        self.assertRegex(displayed(resolve_string(rendered, resource)), route)

    def test_active_gallery_routes_name_the_actual_controls(self):
        keys = ("ui_menu_file", "ui_about_credits23", "ui_image_credits")
        for locale, local in self.locales.items():
            rendered = {**self.locales["values"], **local}
            for resource in ACTIVE_GALLERY:
                if resource not in local:
                    continue
                with self.subTest(locale=locale, resource=resource):
                    self.assertRegex(displayed(local[resource]), route_pattern(rendered, keys))

    def test_final_copyright_paragraph_names_its_actual_panel(self):
        # The earlier check searched the whole manual and passed when its import
        # paragraph was right but its final copyright paragraph still said Help.
        keys = ("ui_menu_file", "ui_about_credits23")
        for locale, local in self.locales.items():
            if MANUAL not in local:
                continue
            rendered = {**self.locales["values"], **local}
            final_paragraph = re.split(r"\\n\\n|\n\s*\n", local[MANUAL])[-1]
            with self.subTest(locale=locale):
                self.assertRegex(displayed(final_paragraph), route_pattern(rendered, keys))

    def test_hebrew_left_arrow_routes_keep_logical_caption_order(self):
        local=self.locales['values-iw'];rendered={**self.locales['values'],**local}
        for keys,resource in [
            (("ui_draw26","ui_category_insert","ui_other_images34"),"ui_paste_hint34"),
            (("ui_menu_file","ui_export_recovery_copy"),"ui_autosave_is_paused_to_protect_that_draft_use"),
            (("ui_menu_file","save20_title"),"ui_autosave_is_paused_to_protect_that_draft_use"),
        ]:
            with self.subTest(route=keys):
                pattern=route_pattern(rendered,keys)
                self.assertRegex(displayed(local[resource]),pattern)
                labels=[caption(rendered[k]) for k in keys]
                self.assertRegex('←'.join(labels),pattern)
                self.assertNotRegex('←'.join(reversed(labels)),pattern)
                self.assertNotRegex('←'.join(labels[:-1]),pattern)
                self.assertNotRegex('←'.join([*labels[:-1],'wrong-caption']),pattern)

    def test_paste_hints_name_the_actual_insert_controls(self):
        # The category caption is ui_category_insert, not the similarly named
        # ui_insert dialog action; Literary Chinese uses distinct words here.
        keys = ("ui_draw26", "ui_category_insert", "ui_other_images34")
        for locale, local in self.locales.items():
            rendered = {**self.locales["values"], **local}
            for resource in ("ui_paste_hint34", "ui_copy_an_area_or_use_file_insert_image"):
                if resource not in local:
                    continue
                with self.subTest(locale=locale, resource=resource):
                    self.assertRegex(displayed(resolve_string(rendered, resource)), route_pattern(rendered, keys))

    def test_paste_alias_resolution_preserves_route_assertions(self):
        rendered = {"hint": "@string/alias", "alias": "@string/text",
                    "text": "Draw > Insert > Other images",
                    "draw": "Draw", "insert": "Insert", "other": "Other images"}
        pattern = route_pattern(rendered, ("draw", "insert", "other"))
        self.assertRegex(displayed(resolve_string(rendered, "hint")), pattern)
        for wrong in ("Other images > Insert > Draw", "Draw > Insert", "Draw > Wrong > Other images"):
            with self.subTest(wrong=wrong):
                mutated = {**rendered, "text": wrong}
                self.assertNotRegex(displayed(resolve_string(mutated, "hint")), pattern)
        with self.assertRaises(KeyError):
            resolve_string({"hint": "@string/missing"}, "hint")
        with self.assertRaisesRegex(AssertionError, "Cyclic string"):
            resolve_string({"hint": "@string/alias", "alias": "@string/hint"}, "hint")

    def test_slovenian_croatian_help_uses_live_reset_caption(self):
        # The colour header dispatches RESET_COLOURS/ui_reset_bw23, not the
        # similarly named unused ui_reset_to_black_white resource.
        for locale in ("values-sl", "values-hr"):
            local = self.locales[locale]
            rendered = {**self.locales["values"], **local}
            for resource in (MANUAL, "ui_help23"):
                with self.subTest(locale=locale, resource=resource):
                    self.assertIn(caption(rendered["ui_reset_bw23"]), displayed(local[resource]))
                    self.assertNotIn(caption(rendered["ui_reset_to_black_white"]), displayed(local[resource]))

    def test_polish_manual_and_quick_help_use_actual_draw_controls(self):
        # The same misleading route appeared outside the separately tested paste
        # hint. Resolve current captions rather than freezing translated prose.
        local = self.locales["values-pl"]
        rendered = {**self.locales["values"], **local}
        keys = ("ui_draw26", "ui_category_insert", "ui_other_images34")
        for resource in (MANUAL, "ui_help23"):
            with self.subTest(resource=resource):
                self.assertRegex(displayed(local[resource]), route_pattern(rendered, keys))
                opening = re.split(r"\\n\\n|\n\s*\n", local[resource])[0]
                self.assertIn(caption(rendered["ui_drawing23"]), displayed(opening))

    def test_cursor_help_includes_the_actual_settings_route(self):
        keys = ("ui_draw26", "ui_drawing23")
        for locale, local in self.locales.items():
            if "ui_cursor_help31" not in local:
                continue
            rendered = {**self.locales["values"], **local}
            with self.subTest(locale=locale):
                self.assertRegex(displayed(local["ui_cursor_help31"]), route_pattern(rendered, keys))

    def test_protected_draft_warning_names_recovery_and_save_as_routes(self):
        # recoverEditor() blocks autosave only when preserving the old draft
        # separately fails. The File menu exports that ZIP; Save as opens the
        # current image's format chooser. ProtectedDraftWarningTest exercises
        # those real handlers, including both PNG/JPEG choices and cancellation.
        # This guard checks every translated warning, not locale-wide fluency.
        resource = "ui_autosave_is_paused_to_protect_that_draft_use"
        for locale, local in self.locales.items():
            if resource not in local:
                continue
            rendered = {**self.locales["values"], **local}
            with self.subTest(locale=locale):
                self.assert_protected_draft_warning_routes(rendered, local[resource])

    def assert_protected_draft_warning_routes(self, rendered, value):
        text = displayed(value)
        self.assertEqual(["%1$s"], re.findall(r"%\d+\$[a-zA-Z]", value))
        recoveries = list(re.finditer(route_pattern(rendered, ("ui_menu_file", "ui_export_recovery_copy")), text))
        saves = list(re.finditer(route_pattern(rendered, ("ui_menu_file", "save20_title")), text))
        # A short Save-as caption can prefix the longer export caption. Such a
        # match is part of the recovery route, not a separate Save-as command.
        saves = [save for save in saves if not any(
            save.start() < recovery.end() and recovery.start() < save.end()
            for recovery in recoveries)]
        self.assertTrue(recoveries, "Missing protected-draft export route")
        self.assertTrue(saves, "Missing current-work Save as route")
        self.assertLess(recoveries[0].end(), saves[0].start())
        # The recommended formats must follow Save as, rather than
        # being mistaken for part of the recovery ZIP export command.
        formats = text[saves[0].end():]
        self.assertIn("png", formats)
        self.assertIn("jpeg", formats)

    def test_protected_draft_routes_allow_shared_caption_prefixes(self):
        rendered = {"ui_menu_file": "File", "ui_export_recovery_copy": "Save recovery ZIP…",
                    "save20_title": "Save…"}
        for arrow in (">", "→", "←"):
            with self.subTest(arrow=arrow):
                self.assert_protected_draft_warning_routes(rendered,
                    f"%1$s File {arrow} Save recovery ZIP…; File {arrow} Save… (PNG / JPEG)")

    def test_protected_draft_routes_reject_missing_separate_save_as(self):
        rendered = {"ui_menu_file": "File", "ui_export_recovery_copy": "Save recovery ZIP…",
                    "save20_title": "Save…"}
        with self.assertRaisesRegex(AssertionError, "Missing current-work Save as route"):
            self.assert_protected_draft_warning_routes(rendered,
                "%1$s File > Save recovery ZIP…; File > Save recovery ZIP… (PNG / JPEG)")

    def test_protected_draft_routes_reject_reversed_order(self):
        rendered = {"ui_menu_file": "File", "ui_export_recovery_copy": "Save recovery ZIP…",
                    "save20_title": "Save…"}
        with self.assertRaises(AssertionError):
            self.assert_protected_draft_warning_routes(rendered,
                "%1$s File > Save… (PNG / JPEG); File > Save recovery ZIP…")

    def test_protected_draft_routes_reject_formats_only_after_recovery(self):
        rendered = {"ui_menu_file": "File", "ui_export_recovery_copy": "Save recovery ZIP…",
                    "save20_title": "Save…"}
        with self.assertRaises(AssertionError):
            self.assert_protected_draft_warning_routes(rendered,
                "%1$s File > Save recovery ZIP… (PNG / JPEG); File > Save…")

    def test_selection_hint_does_not_quote_the_resize_dialog_checkbox(self):
        # Selection uses ui_lock_proportions; ui_lock_aspect_ratio belongs to
        # the size dialog. A native paraphrase need not quote either caption.
        resource = "ui_drag_a_selection_drag_inside_to_move_square"
        for locale, local in self.locales.items():
            if resource not in local:
                continue
            rendered = {**self.locales["values"], **local}
            selection = caption(rendered["ui_lock_proportions"])
            resize = caption(rendered["ui_lock_aspect_ratio"])
            text = displayed(local[resource])
            if selection != resize and selection not in text:
                with self.subTest(locale=locale):
                    self.assertNotIn(resize, text)

    def test_known_show_all_caption_corruptions_do_not_return(self):
        # A substring check would accept 示全部 inside the incorrect 顯示全部變更.
        # These phrases are known mistranslations of the source verb "changes";
        # this is deliberately not a general grammar or fluency classifier.
        corruptions = (
            "Show all changes zoom", "Show all changes view zoom",
            "すべての変更を表示", "顯示全部變更",
            "Afficher toutes les modifications", "Alle Änderungen anzeigen",
            "Показать все изменения", "Montri ĉiujn ŝanĝojn",
            "Ipakita ang lahat ng pagbabago", "Ipakita ang tanang kausaban",
            "Tunjuk semua perubahan",
        )
        for locale, local in self.locales.items():
            for resource in (MANUAL, ASSEMBLY):
                if resource not in local:
                    continue
                text = unicodedata.normalize("NFC", local[resource]).casefold()
                for wrong in corruptions:
                    with self.subTest(locale=locale, resource=resource, wrong=wrong):
                        self.assertNotIn(wrong.casefold(), text)


if __name__ == "__main__":
    unittest.main()
