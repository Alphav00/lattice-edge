package dev.lattice.edge.decision

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DecideTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- Draft: defaults and saving ----

    @Test fun the_default_threshold_is_seventy_percent_and_the_first_tab_is_yes_no() {
        val d = DecideDraft()
        assertEquals(0.70f, d.threshold, 0f)
        assertEquals(DecideMode.YES_NO, d.mode)
    }

    @Test fun a_saved_draft_reopens_on_its_last_mode_with_its_edits() {
        val d = DecideDraft(
            mode = DecideMode.SCORE, situation = "s", threshold = 0.42f,
            options = listOf(DecideOption("a", "first"), DecideOption("b", "second"), DecideOption("c", "third")),
            levels = listOf("low", "mid", "high", "max"),
        )
        assertEquals(d, DecideDraft.decode(DecideDraft.encode(d)))
    }

    @Test fun opening_the_screen_puts_the_slider_back_to_seventy_and_keeps_the_rest() {
        val moved = DecideDraft(
            mode = DecideMode.CHOICE, situation = "s", condition = "c", threshold = 0.5f,
            options = listOf(DecideOption("call", "ring them"), DecideOption("wait", "hold off")),
            levels = listOf("a", "b", "c", "d"),
        )
        val opened = moved.atOpen()
        assertEquals(0.70f, opened.threshold, 0f)
        assertEquals(moved.copy(threshold = 0.70f), opened)
    }

    @Test fun reset_restores_every_input_but_keeps_the_tab() {
        val edited = DecideDraft(
            mode = DecideMode.SCORE, situation = "s", condition = "c", threshold = 0.4f,
            options = listOf(DecideOption("x", "y")), levels = listOf("1", "2", "3", "4", "5", "6", "7"),
        )
        val r = edited.reset()
        assertEquals(DecideDraft(mode = DecideMode.SCORE), r)
        assertEquals(3, r.levels.size)
        assertEquals(0.70f, r.threshold, 0f)
    }

    @Test fun an_unreadable_or_missing_draft_gives_the_defaults() {
        assertEquals(DecideDraft(), DecideDraft.decode(null))
        assertEquals(DecideDraft(), DecideDraft.decode("{not json"))
    }

    @Test fun a_saved_threshold_out_of_range_is_pulled_back() {
        val raw = DecideDraft.encode(DecideDraft()).replace("0.7", "1.5")
        assertEquals(DecideDraft.MAX_THRESHOLD, DecideDraft.decode(raw).threshold, 0f)
    }

    // ---- Draft to request ----

    @Test fun no_situation_and_no_photo_is_refused() {
        assertTrue(DecideCheck.request(DecideDraft(situation = "  "), hasPhoto = false) is DecideCheck.Result.Bad)
    }

    @Test fun a_photo_alone_is_enough() {
        val r = DecideCheck.request(DecideDraft(situation = ""), hasPhoto = true)
        assertTrue(r is DecideCheck.Result.Ok)
    }

    @Test fun yes_no_carries_the_slider_threshold() {
        val r = DecideCheck.request(DecideDraft(situation = "s", threshold = 0.8f), false) as DecideCheck.Result.Ok
        assertEquals(0.8f, (r.request as DecisionRequest.YesNo).threshold, 0f)
    }

    @Test fun choice_skips_blank_rows_names_description_only_rows_and_refuses_duplicates() {
        val ok = DecideCheck.request(
            DecideDraft(
                mode = DecideMode.CHOICE, situation = "s",
                options = listOf(DecideOption("a", "first"), DecideOption("", ""), DecideOption("", "Bike: ride in")),
            ),
            false,
        ) as DecideCheck.Result.Ok
        assertEquals(listOf("a", "Bike"), (ok.request as DecisionRequest.Choice).options.keys.toList())

        val dup = DecideCheck.request(
            DecideDraft(mode = DecideMode.CHOICE, situation = "s", options = listOf(DecideOption("A", "x"), DecideOption("a", "y"))),
            false,
        )
        assertTrue(dup is DecideCheck.Result.Bad)
    }

    @Test fun choice_needs_two_options_and_score_needs_two_levels() {
        assertTrue(DecideCheck.request(DecideDraft(mode = DecideMode.CHOICE, situation = "s", options = listOf(DecideOption("a"))), false) is DecideCheck.Result.Bad)
        assertTrue(DecideCheck.request(DecideDraft(mode = DecideMode.SCORE, situation = "s", levels = listOf("only", " ")), false) is DecideCheck.Result.Bad)
    }

    // ---- View ----

    private val yesNo = DecisionRequest.YesNo("s", "c", 0.7f)

    @Test fun moving_the_threshold_flips_the_verdict_without_a_new_answer() {
        val a = DecisionAnswer.Verdict(true, 0.74f, 0.48f)
        assertEquals("Yes", DecideView.of(a, yesNo, 0.70f).headline)
        assertEquals("No", DecideView.of(a, yesNo, 0.80f).headline)
        assertEquals("Yes", DecideView.of(a, yesNo, 0.74f).headline)
        assertEquals(0.80f, DecideView.of(a, yesNo, 0.80f).threshold!!, 0f)
    }

    @Test fun yes_no_bars_sum_to_one_and_mark_the_verdict() {
        val v = DecideView.of(DecisionAnswer.Verdict(false, 0.3f, 0.4f), yesNo, 0.7f)
        assertEquals(1f, v.bars.sumOf { it.p.toDouble() }.toFloat(), 1e-6f)
        assertTrue(v.bars.single { it.chosen }.label == "No")
        assertEquals("Turns to Yes if the threshold drops to 30% or lower.", v.change)
    }

    @Test fun the_shown_percent_never_contradicts_the_verdict() {
        val no = DecideView.of(DecisionAnswer.Verdict(false, 0.697f, 0.4f), yesNo, 0.70f)
        assertEquals("No", no.headline)
        assertEquals("69%", no.bars[0].percent)
        assertEquals("31%", no.bars[1].percent)
        assertTrue(no.detail.startsWith("69% likely yes"))
        val yes = DecideView.of(DecisionAnswer.Verdict(true, 0.7f, 0.4f), yesNo, 0.70f)
        assertEquals("Yes", yes.headline)
        assertEquals("70%", yes.bars[0].percent)
    }

    @Test fun gallery_shaped_photo_answers_are_read_too() {
        val v = DecideSchema.parse("""{"results":{"q":{"selected_key":"yes","probabilities":{"yes":0.8,"no":0.2}}}}""", yesNo) as DecisionAnswer.Verdict
        assertEquals(0.8f, v.probabilityYes, 1e-6f)
        val s = DecideSchema.parse("""{"results":{"q":{"probabilities":{"0":0.25,"1":0.75}}}}""", DecisionRequest.Score("s", listOf("lo", "hi"))) as DecisionAnswer.Scored
        assertEquals(listOf(0.25f, 0.75f), s.probabilities)
    }

    @Test fun choice_view_ranks_bars_and_names_what_is_still_plausible() {
        val req = DecisionRequest.Choice("s", linkedMapOf("bus" to "take the bus", "bike" to "ride the bike", "walk" to "walk there"))
        val a = DecisionAnswer.Pick("bike", 0.5f, mapOf("bus" to 0.3f, "bike" to 0.6f, "walk" to 0.1f), listOf("bike", "bus"))
        val v = DecideView.of(a, req)
        assertEquals("bike", v.headline)
        assertEquals("ride the bike", v.detail)
        assertEquals(listOf("bike", "bus", "walk"), v.bars.map { it.label })
        assertTrue(v.change!!.contains("bus"))
    }

    @Test fun score_view_reads_levels_lowest_first() {
        val req = DecisionRequest.Score("s", listOf("low", "mid", "high"))
        val v = DecideView.of(DecideMath.scored(listOf(0.1f, 0.2f, 0.7f)), req)
        assertEquals("Level 3 of 3", v.headline)
        assertEquals("high", v.detail)
        assertEquals(listOf("1", "2", "3"), v.bars.map { it.label })
        assertTrue(v.change!!.startsWith("Expected level 2.6 of 3."))
    }

    @Test fun expected_level_is_zero_based_and_ignores_bad_numbers() {
        val s = DecideMath.scored(listOf(0f, 1f, Float.NaN))
        assertEquals(1f, s.expected, 1e-6f)
        assertEquals(0f, s.probabilities[2], 0f)
    }

    @Test fun confidence_is_zero_for_a_coin_toss_and_one_when_certain() {
        assertEquals(0f, DecideMath.binaryConfidence(0.5f), 1e-6f)
        assertEquals(1f, DecideMath.spreadConfidence(listOf(1f, 0f, 0f)), 1e-6f)
        assertEquals(0f, DecideMath.spreadConfidence(listOf(0.25f, 0.25f, 0.25f, 0.25f)), 1e-6f)
    }

    // ---- Photo schema and answer ----

    @Test fun schemas_match_google_samples_shape() {
        val yes = Json.parseToJsonElement(DecideSchema.build(yesNo)).jsonObject["questions"]!!.jsonObject["q"]!!.jsonObject
        assertEquals("boolean", yes["type"]!!.jsonPrimitive.content)
        assertEquals("c", yes["condition"]!!.jsonPrimitive.content)
        // The slider threshold never reaches the model, so one prewarmed schema serves every position.
        assertNull(yes["threshold"])
        assertEquals(DecideSchema.build(yesNo), DecideSchema.build(yesNo.copy(threshold = 0.3f)))

        val choice = Json.parseToJsonElement(DecideSchema.build(DecisionRequest.Choice("s", linkedMapOf("a" to "x", "b" to "y"))))
            .jsonObject["questions"]!!.jsonObject["q"]!!.jsonObject
        assertEquals(2, choice["choices"]!!.jsonArray.size)

        val score = Json.parseToJsonElement(DecideSchema.build(DecisionRequest.Score("s", listOf("lo", "hi"))))
            .jsonObject["questions"]!!.jsonObject["q"]!!.jsonObject
        assertEquals("0", score["rubric"]!!.jsonArray[0].jsonObject["key"]!!.jsonPrimitive.content)
    }

    @Test fun photo_answers_are_read_for_every_tab() {
        val v = DecideSchema.parse("""{"results":{"q":{"value":true,"probability_true":0.81,"confidence":0.6}}}""", yesNo)
        assertEquals(DecisionAnswer.Verdict(true, 0.81f, 0.6f), v)

        val req = DecisionRequest.Choice("s", linkedMapOf("a" to "x", "b" to "y"))
        val p = DecideSchema.parse("""{"results":{"q":{"selected_key":"b","probabilities":{"a":0.2,"b":0.8}}}}""", req) as DecisionAnswer.Pick
        assertEquals("b", p.key)
        assertEquals(listOf("a", "b"), p.probabilities.keys.toList())

        val s = DecideSchema.parse("""{"results":{"q":{"expected_score":9,"probabilities":[0.5,0.5]}}}""", DecisionRequest.Score("s", listOf("lo", "hi"))) as DecisionAnswer.Scored
        assertEquals(0.5f, s.expected, 1e-6f)
    }

    @Test fun a_photo_verdict_uses_the_screen_threshold_not_the_models() {
        val v = DecideSchema.parse("""{"q":{"value":true,"probability_true":0.6}}""", yesNo) as DecisionAnswer.Verdict
        assertFalse(v.yes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun a_photo_answer_without_a_result_is_an_error() {
        DecideSchema.parse("""{"results":{}}""", yesNo)
    }

    // ---- Host ----

    private class PhotoEngine(private val photos: Boolean) : DecisionEngine {
        var closed = false
        var photoCalls = 0
        override fun decide(request: DecisionRequest): DecisionAnswer = DecisionAnswer.Verdict(true, 0.9f, 0.8f)
        override fun decidePhoto(jpeg: ByteArray, request: DecisionRequest): DecisionAnswer {
            photoCalls++
            // The way MediaPipe fails on a text-only model: a native/state error, not UnsupportedOperationException.
            if (!photos) throw IllegalStateException("Input tensor not found: image")
            return DecisionAnswer.Verdict(false, 0.2f, 0.6f)
        }
        override fun close() { closed = true }
    }

    @Test fun the_screen_says_when_the_model_is_missing() = runBlocking {
        val host = DecisionHost({ null }, { PhotoEngine(true) })
        assertEquals(DecisionHost.ScreenRun.Failed(DecisionHost.SCREEN_NOT_INSTALLED), host.decide(yesNo))
    }

    @Test fun the_screen_runs_text_and_photo_through_the_same_engine() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        var opened = 0
        val engine = PhotoEngine(true)
        val host = DecisionHost({ file }, { opened++; engine })
        val text = host.decide(yesNo) as DecisionHost.ScreenRun.Done
        val photo = host.decide(yesNo, byteArrayOf(1, 2, 3)) as DecisionHost.ScreenRun.Done
        assertEquals(DecisionAnswer.Verdict(true, 0.9f, 0.8f), text.answer)
        assertEquals(DecisionAnswer.Verdict(false, 0.2f, 0.6f), photo.answer)
        assertEquals(1, opened)
        assertEquals(1, engine.photoCalls)
    }

    @Test fun a_model_without_photos_says_so_in_one_sentence_and_stays_loaded() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engine = PhotoEngine(false)
        var opened = 0
        val logged = mutableListOf<Throwable>()
        val host = DecisionHost({ file }, { opened++; engine }, onPhotoError = { logged += it })
        val r = host.decide(yesNo, byteArrayOf(1))
        assertEquals(DecisionHost.ScreenRun.Failed(DecisionHost.PHOTO_UNSUPPORTED), r)
        assertFalse((r as DecisionHost.ScreenRun.Failed).message.contains("tensor"))
        assertEquals("Input tensor not found: image", logged.single().message)
        assertFalse(engine.closed)
        assertNotNull(host.decide(yesNo) as? DecisionHost.ScreenRun.Done)
        assertEquals(1, opened)
    }

    @Test fun the_unsupported_default_also_takes_the_one_sentence_path() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engine = object : DecisionEngine {
            var closed = false
            override fun decide(request: DecisionRequest): DecisionAnswer = DecisionAnswer.Verdict(true, 0.9f, 0.8f)
            override fun close() { closed = true }
        }
        val host = DecisionHost({ file }, { engine })
        assertEquals(DecisionHost.ScreenRun.Failed(DecisionHost.PHOTO_UNSUPPORTED), host.decide(yesNo, byteArrayOf(1)))
        assertFalse(engine.closed)
    }

    @Test fun a_text_failure_still_closes_the_engine() = runBlocking {
        val file = tmp.newFile("m.litertlm")
        val engine = object : DecisionEngine {
            var closed = false
            override fun decide(request: DecisionRequest): DecisionAnswer = throw IllegalStateException("native crash")
            override fun close() { closed = true }
        }
        val host = DecisionHost({ file }, { engine })
        assertTrue(host.decide(yesNo) is DecisionHost.ScreenRun.Failed)
        assertTrue(engine.closed)
    }

    @Test fun score_json_for_agents_lists_level_probabilities() {
        val j = Json.parseToJsonElement(DecisionFormat.toJson(DecideMath.scored(listOf(0.25f, 0.75f)))).jsonObject
        assertEquals("score", j["type"]!!.jsonPrimitive.content)
        assertEquals(2, j["probabilities"]!!.jsonArray.size)
        assertNull(j["warnings"])
    }
}
