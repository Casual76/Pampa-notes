"""
Le prove di Cohere Transcribe 2 nel companion, senza modelli e senza GPU:

    .venv\\Scripts\\python.exe -m unittest test_cohere -v

dalla cartella `companion`. Il processo di Cohere e' finto (un oggetto che risponde come risponderebbe
[cohere_worker]); una prova sola lancia il processo vero, ma senza modello, per il canale JSON.
"""

from __future__ import annotations

import importlib.util
import json
import sys
import types
import unittest
from pathlib import Path
from unittest import mock

import cohere_engine as ce
import cohere_worker as cw
import config
import whisperx_server as server
from test_companion import StateMixin

HERE = Path(__file__).resolve().parent


def row(offset: float, duration: float, text: str, words: list | None = None, unaligned: list | None = None) -> dict:
    return {"offset": offset, "duration": duration, "text": text, "words": words or [], "unaligned": unaligned or [], "error": None}


# --- le righe diventano segmenti -----------------------------------------------------------------


class SegmentsFromRowsTest(unittest.TestCase):
    def test_sentences_end_at_their_full_stop(self) -> None:
        words = [["Oggi", 1.0, 1.3], ["Kant.", 1.3, 1.8], ["Poi", 2.0, 2.2], ["Fichte?", 2.2, 2.9]]
        segments = ce.segments_from_rows([row(0, 30, "Oggi Kant. Poi Fichte?", words)], "it")
        self.assertEqual([s["text"] for s in segments], ["Oggi Kant.", "Poi Fichte?"])
        self.assertEqual((segments[0]["start"], segments[0]["end"]), (1.0, 1.8))
        self.assertEqual((segments[1]["start"], segments[1]["end"]), (2.0, 2.9))
        self.assertEqual(segments[1]["words"][0], {"word": "Poi", "start": 2.0, "end": 2.2, "score": None})

    def test_a_pause_splits_even_without_punctuation(self) -> None:
        # Le pause restano fra un segmento e l'altro, dove l'app le vede (`TranscriptParagraphs`).
        words = [["e", 1.0, 1.2], ["quindi", 1.2, 1.6], ["dicevamo", 4.0, 4.5]]
        segments = ce.segments_from_rows([row(0, 30, "e quindi dicevamo", words)], "it")
        self.assertEqual([s["text"] for s in segments], ["e quindi", "dicevamo"])

    def test_a_sentence_goes_on_across_rows(self) -> None:
        # Cohere taglia i pezzi da trenta secondi nel punto piu' quieto: spesso a meta' frase.
        first = row(0, 30, "la critica della", [["la", 28.0, 28.2], ["critica", 28.2, 28.8], ["della", 28.8, 29.5]])
        second = row(30, 30, "ragion pura.", [["ragion", 30.1, 30.5], ["pura.", 30.5, 31.0]])
        segments = ce.segments_from_rows([first, second], "it")
        self.assertEqual([s["text"] for s in segments], ["la critica della ragion pura."])

    def test_words_without_times_stay_in_the_text_at_their_place(self) -> None:
        words = [["nel", 1.0, 1.2], ["1781", None, None]]
        timed = row(0, 30, "nel 1781 Kant.", [["nel", 1.0, 1.2], ["Kant.", 1.9, 2.3]], unaligned=[["1781", 1]])
        segments = ce.segments_from_rows([timed], "it")
        self.assertEqual(segments[0]["text"], "nel 1781 Kant.")
        self.assertEqual([w["start"] for w in segments[0]["words"]], [1.0, None, 1.9])
        self.assertIsNotNone(words)

    def test_a_row_without_times_is_spread_over_the_row(self) -> None:
        segments = ce.segments_from_rows([row(60, 10, "aaaa bbbb")], "it")
        self.assertEqual(segments[0]["text"], "aaaa bbbb")
        self.assertEqual((segments[0]["start"], segments[0]["end"]), (60.0, 70.0))
        self.assertEqual(segments[0]["words"][1]["start"], 65.0)

    def test_long_runs_are_cut_at_a_comma_then_anywhere(self) -> None:
        words = [[f"parola{i}{',' if i == 85 else ''}", i * 0.3, i * 0.3 + 0.25] for i in range(200)]
        segments = ce.segments_from_rows([row(0, 60, " ".join(w[0] for w in words), words)], "it")
        self.assertTrue(segments[0]["text"].endswith("parola85,"), segments[0]["text"][-30:])
        self.assertTrue(all(len(s["words"]) <= ce.SEGMENT_MAX_WORDS * 1.5 for s in segments))
        self.assertEqual(sum(len(s["words"]) for s in segments), 200, "nessuna parola persa")

    def test_chinese_and_japanese_have_no_spaces(self) -> None:
        segments = ce.segments_from_rows([row(0, 5, "你好世界。", [["你好", 0.1, 0.5], ["世界。", 0.5, 1.0]])], "zh")
        self.assertEqual(segments[0]["text"], "你好世界。")

    def test_empty_rows_give_nothing(self) -> None:
        self.assertEqual(ce.segments_from_rows([row(0, 30, ""), row(30, 30, "   ")], "it"), [])


# --- il processo, finto e vero -------------------------------------------------------------------


class FakeProcess:
    """Risponde come [cohere_worker]: gli eventi si preparano prima, i messaggi mandati si guardano dopo."""

    def __init__(self, script: list[dict]) -> None:
        self.script = list(script)
        self.sent: list[dict] = []
        self.closed = False
        # Per ogni evento servito: il file segnale dell'annullamento c'era?
        self.cancel_seen: list[bool] = []

    def send(self, message: dict) -> None:
        self.sent.append(message)

    def next(self, timeout: float | None) -> dict:
        if not self.script:
            raise ce.CohereWorkerDied("finito")
        event = dict(self.script.pop(0))
        asks = [m for m in self.sent if m.get("op") == "transcribe"]
        if asks:
            self.cancel_seen.append(Path(asks[-1]["cancel"]).exists())
        if event.get("id") == "$job":
            event["id"] = next(m["id"] for m in reversed(self.sent) if m["op"] == "transcribe")
        return event

    def alive(self) -> bool:
        return not self.closed

    def close(self) -> None:
        self.closed = True


def model_with(script: list[dict]) -> tuple[ce.CohereModel, FakeProcess]:
    process = FakeProcess([{"event": "loaded", "device": "cuda", "dtype": "bfloat16", "load_s": 1.0}, *script])
    return ce.CohereModel(Path("py"), Path("snap"), "cuda", process=process), process


class CohereModelTest(unittest.TestCase):
    def test_a_result_becomes_segments_with_progress_on_the_way(self) -> None:
        model, process = model_with([
            {"event": "progress", "id": "$job", "done": 1, "total": 2},
            {"event": "result", "id": "$job", "rows": [row(0, 30, "Ciao.", [["Ciao.", 0.5, 1.0]])]},
        ])
        seen: list[float] = []
        out = model.transcribe([0.0] * 16000, batch_size=4, language="it", progress_callback=seen.append, mode="verbatim")
        self.assertEqual(out["language"], "it")
        self.assertEqual(out["segments"][0]["text"], "Ciao.")
        self.assertEqual(seen, [50.0])
        load, ask = process.sent
        self.assertEqual((load["op"], load["device"]), ("load", "cuda"))
        self.assertEqual((ask["op"], ask["language"], ask["mode"], ask["batch_size"]), ("transcribe", "it", "verbatim", 4))
        self.assertFalse(Path(ask["audio"]).exists(), "il file dell'audio se ne va a lavoro finito")

    def test_a_language_cohere_does_not_know_is_not_passed(self) -> None:
        model, process = model_with([{"event": "result", "id": "$job", "rows": []}])
        model.transcribe([0.0] * 100, language="ru")
        self.assertIsNone(process.sent[-1]["language"])

    def test_out_of_memory_is_recognised_by_the_server(self) -> None:
        model, _ = model_with([{"event": "error", "id": "$job", "kind": "oom", "message": "CUDA out of memory"}])
        with self.assertRaises(ce.CohereOutOfMemory) as caught:
            model.transcribe([0.0] * 100, language="it")
        self.assertTrue(server.is_oom(caught.exception), "run_job deve poter dimezzare il lotto e ripiegare")

    def test_other_errors_are_cohere_errors(self) -> None:
        model, _ = model_with([{"event": "error", "id": "$job", "kind": "error", "message": "rotto"}])
        with self.assertRaises(ce.CohereError):
            model.transcribe([0.0] * 100, language="it")

    def test_a_cancelled_job_is_stopped_and_drained(self) -> None:
        class Stop(Exception):
            pass

        def stop(_percent: float) -> None:
            raise Stop()

        model, process = model_with([
            {"event": "progress", "id": "$job", "done": 1, "total": 4},
            {"event": "progress", "id": "$job", "done": 2, "total": 4},
            {"event": "error", "id": "$job", "kind": "cancelled", "message": "annullata"},
            {"event": "result", "id": "dopo", "rows": []},
        ])
        with self.assertRaises(Stop):
            model.transcribe([0.0] * 100, language="it", progress_callback=stop)
        ask = process.sent[-1]
        self.assertEqual(ask["op"], "transcribe", "niente piu' «cancel» su stdin: il worker non lo legge mentre lavora")
        self.assertEqual(process.cancel_seen, [False, True, True], "il file segnale c'e' da quando si annulla")
        self.assertFalse(Path(ask["cancel"]).exists(), "e alla fine se ne va, con l'audio")
        self.assertEqual(process.script, [{"event": "result", "id": "dopo", "rows": []}], "le righe del lavoro annullato si leggono tutte")

    def test_a_load_that_runs_out_of_memory_closes_the_process(self) -> None:
        process = FakeProcess([{"event": "error", "op": "load", "kind": "oom", "message": "out of memory"}])
        with self.assertRaises(ce.CohereOutOfMemory):
            ce.CohereModel(Path("py"), Path("snap"), "cuda", process=process)
        self.assertTrue(process.closed)

    def test_bound_carries_the_mode(self) -> None:
        model, process = model_with([{"event": "result", "id": "$job", "rows": []}])
        ce.Bound(model, "verbatim").transcribe([0.0] * 100, batch_size=2, language="it", chunk_size=15)
        self.assertEqual(process.sent[-1]["mode"], "verbatim")


class WorkerHelpersTest(unittest.TestCase):
    def test_windows_are_cut_in_the_quietest_place(self) -> None:
        import numpy

        samples = numpy.full(100_000, 0.5, dtype=numpy.float32)
        samples[36_600:38_200] = 0.0  # il punto quieto, dentro la ricerca (a passi da 1600 dopo 35 000)
        bounds = cw.split_points(samples, window=40_000, search=5_000, quiet=1_600)
        self.assertEqual(bounds[0], 0)
        self.assertEqual(bounds[-1], 100_000)
        self.assertEqual(bounds[1], 36_600)
        self.assertTrue(all(b - a <= 40_000 for a, b in zip(bounds, bounds[1:])))

    def test_short_audio_is_one_window(self) -> None:
        import numpy

        self.assertEqual(cw.split_points(numpy.zeros(1000, dtype=numpy.float32), 40_000, 5_000), [0, 1000])

    def test_dtype(self) -> None:
        self.assertEqual(cw.pick_dtype("auto", "cuda", True), "bfloat16")
        self.assertEqual(cw.pick_dtype("auto", "cuda", False), "float16")
        self.assertEqual(cw.pick_dtype("auto", "cpu", False), "float32")
        self.assertEqual(cw.pick_dtype("float16", "cpu", False), "float16")

    def test_oom(self) -> None:
        self.assertTrue(cw.is_oom(RuntimeError("CUDA out of memory. Tried to allocate")))
        self.assertTrue(cw.is_oom(type("OutOfMemoryError", (RuntimeError,), {})("x")))
        self.assertFalse(cw.is_oom(ValueError("file rotto")))


@unittest.skipUnless(
    importlib.util.find_spec("torch") and importlib.util.find_spec("transformers"), "serve torch con transformers per il canale vero"
)
class RealProcessTest(unittest.TestCase):
    """Il processo vero, senza modello: il canale JSON, gli errori, la chiusura."""

    def test_ready_error_and_close(self) -> None:
        process = ce.CohereProcess(Path(sys.executable))
        try:
            self.assertIn("torch", process.versions)
            process.send({"op": "transcribe", "id": "x", "audio": "nessuno.f32"})
            event = process.next(60)
            self.assertEqual((event["event"], event["id"], event["kind"]), ("error", "x", "error"))
            self.assertIn("modello non caricato", event["message"])
            self.assertTrue(process.alive(), "un lavoro andato male non chiude il processo")
            # Il server se ne va: stdin si chiude, e il worker esce da se'.
            process.proc.stdin.close()
            process.proc.wait(timeout=30)
            self.assertFalse(process.alive())
        finally:
            process.close()
        self.assertFalse(process.alive())


class InstalledTest(unittest.TestCase):
    def test_the_python_comes_from_the_environment(self) -> None:
        with mock.patch.dict("os.environ", {"PAMPA_COHERE_PYTHON": sys.executable}):
            self.assertEqual(ce.python_path(None), Path(sys.executable))
        self.assertEqual(ce.python_path(sys.executable), Path(sys.executable))

    def test_a_missing_model_is_not_installed(self) -> None:
        with mock.patch.object(ce, "snapshot_path", return_value=None):
            self.assertFalse(ce.installed(sys.executable))

    def test_names(self) -> None:
        self.assertTrue(ce.is_cohere("cohere-transcribe-2"))
        self.assertTrue(ce.is_cohere("Cohere-Transcribe-2"))
        self.assertFalse(ce.is_cohere("large-v3"))
        self.assertFalse(ce.is_cohere(None))


# --- il server ----------------------------------------------------------------------------------


class VramTest(StateMixin, unittest.TestCase):
    def test_cohere_has_its_own_row_and_never_steps_down(self) -> None:
        self.assertEqual(server.model_family("cohere-transcribe-2"), ce.COHERE_MODEL)
        self.assertEqual(server.downgrade_chain("cohere-transcribe-2", "int8_float16"), [(ce.COHERE_MODEL, "bfloat16")])
        plan = server.plan_vram("cohere-transcribe-2", "", 16, 12.0)
        self.assertEqual((plan["model"], plan["compute_type"], plan["downgraded"], plan["fits"]), (ce.COHERE_MODEL, "bfloat16", False, True))
        self.assertGreaterEqual(plan["batch_size"], 4)
        tiny = server.plan_vram("cohere-transcribe-2", "", 16, 4.0)
        self.assertFalse(tiny["fits"], "su una scheda da 4 GB Cohere non ci sta: va sul processore")
        self.assertEqual(tiny["model"], ce.COHERE_MODEL, "e non scende a un altro modello")

    def test_on_the_processor_cohere_is_float32_with_a_small_batch(self) -> None:
        tunables = server.tunables_of(dict(config.DEFAULTS, model="cohere-transcribe-2", compute_type="int8"))
        plan = server.decide_vram(tunables, "cpu", None)
        self.assertEqual((plan["model"], plan["compute_type"], plan["batch_size"]), (ce.COHERE_MODEL, "float32", server.CPU_BATCH_SIZE))
        whisper = server.decide_vram(server.tunables_of(dict(config.DEFAULTS, model="small", compute_type="")), "cpu", None)
        self.assertEqual((whisper["compute_type"], whisper["batch_size"]), ("int8", 16), "Whisper sul processore resta com'era")

    def test_int8_does_not_shrink_cohere(self) -> None:
        self.assertEqual(
            server.estimate_vram_gb("cohere-transcribe-2", "int8_float16", 4), server.estimate_vram_gb("cohere-transcribe-2", "", 4)
        )


class TunablesTest(StateMixin, unittest.TestCase):
    def test_the_new_keys_are_checked(self) -> None:
        current = server.tunables_of(dict(config.DEFAULTS))
        self.assertEqual(server.validate_tunables({"transcript_mode": "verbatim"}, current)["transcript_mode"], "verbatim")
        self.assertTrue(server.validate_tunables({"cohere_realign": True}, current)["cohere_realign"])
        self.assertEqual(server.validate_tunables({"whisper_model": "medium"}, current)["whisper_model"], "medium")
        self.assertEqual(server.validate_tunables({"model": "cohere-transcribe-2"}, current)["model"], ce.COHERE_MODEL)
        for bad in ({"transcript_mode": "tutto"}, {"cohere_realign": "si"}, {"whisper_model": "cohere-transcribe-2"}):
            with self.assertRaises(ValueError):
                server.validate_tunables(bad, current)


class AdoptTest(StateMixin, unittest.TestCase):
    def test_once_and_only_when_installed(self) -> None:
        settings = dict(config.DEFAULTS, model="medium")
        with mock.patch.object(ce, "installed", return_value=False), mock.patch.object(config, "set_values") as write:
            self.assertEqual(server.adopt_cohere(settings), settings)
        write.assert_not_called()
        with mock.patch.object(ce, "installed", return_value=True), mock.patch.object(config, "set_values") as write, \
                self.assertLogs("pampa", level="INFO"):
            adopted = server.adopt_cohere(settings, Path("config.json"))
        self.assertEqual((adopted["model"], adopted["whisper_model"], adopted["cohere_adopted"]), (ce.COHERE_MODEL, "medium", True))
        write.assert_called_once_with({"cohere_adopted": True, "model": ce.COHERE_MODEL, "whisper_model": "medium"}, Path("config.json"))
        with mock.patch.object(ce, "installed", return_value=True), mock.patch.object(config, "set_values") as write:
            self.assertEqual(server.adopt_cohere(adopted), adopted, "una volta sola: poi il modello lo sceglie l'utente")
        write.assert_not_called()


class FakeCohere:
    """Il modello di Cohere in memoria, finto: si chiude e dice se e' vivo."""

    def __init__(self, *args, **kwargs) -> None:
        self.args = args
        self.closed = False

    def alive(self) -> bool:
        return not self.closed

    def close(self) -> None:
        self.closed = True


class EnsureCohereTest(StateMixin, unittest.TestCase):
    def setUp(self) -> None:
        super().setUp()
        self._model = (server.STATE["model"], server.STATE.get("loaded_as"))
        server.STATE.update(model=None, loaded_as=None, device="cuda")

    def tearDown(self) -> None:
        server.STATE["model"], server.STATE["loaded_as"] = self._model
        super().tearDown()

    def test_load_reuse_reload_when_dead_and_unload_closes(self) -> None:
        with mock.patch.object(server, "cohere_paths", return_value=(Path("py"), Path("snap"))), \
                mock.patch.object(ce, "CohereModel", FakeCohere), mock.patch.object(server, "vram_gb", return_value=0.0), \
                self.assertLogs("pampa", level="INFO"):
            engine = server.Engine("cohere-transcribe-2", "float16")
            self.assertEqual(engine.compute_type, "bfloat16", "sulla scheda: il tipo dei pesi")
            bound = engine.main_model()
            first = server.STATE["model"]
            self.assertIsInstance(bound, ce.Bound)
            self.assertEqual(bound.mode, "clean")
            self.assertEqual(first.args[2], "cuda")
            engine.main_model()
            self.assertIs(server.STATE["model"], first, "vivo: non si ricarica")
            first.closed = True
            engine.main_model()
            self.assertIsNot(server.STATE["model"], first, "morto da solo: si ricarica")
            second = server.STATE["model"]
            server.unload_model("prova")
            self.assertTrue(second.closed, "scaricarlo chiude il processo")
            self.assertIsNone(server.STATE["model"])

    def test_cohere_keeps_its_own_times_unless_asked(self) -> None:
        engine = server.Engine("cohere-transcribe-2")
        segments = [{"start": 0.0, "end": 1.0, "text": "Ciao.", "words": [{"word": "Ciao.", "start": 0.1, "end": 0.9}]}]
        server.STATE["tunables"] = dict(server.STATE["tunables"], cohere_realign=False)
        self.assertIs(engine.align(segments, "it", None, "cuda"), segments)

    def test_cohere_is_never_downloaded_on_the_fly(self) -> None:
        self.assertFalse(server.Engine("cohere-transcribe-2").needs_download())
        with mock.patch.object(server, "whisper_cached", return_value=False):
            self.assertTrue(server.Engine("large-v3", "float16").needs_download())


class RoutingTest(StateMixin, unittest.TestCase):
    """Chi trascrive davvero: Cohere, o WhisperX per la lingua, per un errore, o perche' Cohere non c'e'."""

    def setUp(self) -> None:
        super().setUp()
        server.STATE.update(name="cohere-transcribe-2", compute_type="bfloat16", batch_size=8, device="cuda")
        server.STATE["tunables"] = dict(server.STATE["tunables"], transcript_mode="clean", whisper_model="large-v3")

    def run_transcribe(self, language, installed=True, spoken=None, cohere_fails=False, mode=None, prompt="Fichte"):
        calls: list[dict] = []

        def fake_transcribe_audio(audio, sample_rate, lang, progress, engine, max_minutes=None, prompt=None, **rest):
            calls.append({"engine": engine, "language": lang, "prompt": prompt, **rest})
            if cohere_fails and engine.cohere:
                raise ce.CohereWorkerDied("il processo di Cohere e' uscito")
            return {"segments": [], "language": lang or "it", "device_used": "cuda", "batch_size": 8, "alignment": "ok", "chunks": 1}

        fake_audio = types.SimpleNamespace(SAMPLE_RATE=16000)
        plan = {"model": "large-v3", "compute_type": "float16", "batch_size": 6}
        with mock.patch.dict(sys.modules, {"whisperx": types.ModuleType("whisperx"), "whisperx.audio": fake_audio}), \
                mock.patch.object(server, "load_audio", return_value=[0.0] * 16000), \
                mock.patch.object(server, "probe_duration", return_value=1.0), \
                mock.patch.object(server, "replan_for_job"), \
                mock.patch.object(server, "plan_for_job", return_value=plan), \
                mock.patch.object(server, "describe_plan", return_value="large-v3 float16 lotto 6"), \
                mock.patch.object(server, "cohere_installed", return_value=installed), \
                mock.patch.object(server, "spoken_language", return_value=spoken) as detect, \
                mock.patch.object(server, "transcribe_audio", fake_transcribe_audio), \
                mock.patch.object(server.log, "info"), mock.patch.object(server.log, "warning"):
            result = server._transcribe("x.m4a", language, server.JobProgress(), prompt=prompt, transcript_mode=mode)
        return calls, result, detect

    def test_italian_goes_to_cohere_clean_without_the_vocabulary(self) -> None:
        calls, result, detect = self.run_transcribe("it")
        self.assertEqual(len(calls), 1)
        self.assertTrue(calls[0]["engine"].cohere)
        self.assertIsNone(calls[0]["prompt"], "Cohere non ha un prompt: niente eco del vocabolario da cercare")
        self.assertEqual((result["engine_used"], result["fallback"], result["transcript_mode"]), ("cohere", None, "clean"))
        detect.assert_not_called()

    def test_verbatim_reaches_the_engine(self) -> None:
        calls, result, _ = self.run_transcribe("it", mode="verbatim")
        self.assertEqual(calls[0]["engine"].transcript_mode, "verbatim")
        self.assertEqual(result["transcript_mode"], "verbatim")

    def test_a_language_cohere_does_not_know_goes_to_whisper(self) -> None:
        calls, result, _ = self.run_transcribe("ru")
        self.assertEqual((calls[0]["engine"].name, calls[0]["prompt"]), ("large-v3", "Fichte"))
        self.assertEqual((result["engine_used"], result["fallback"], result["transcript_mode"]), ("whisperx", "language", None))

    def test_without_a_language_the_detected_one_decides(self) -> None:
        calls, result, _ = self.run_transcribe(None, spoken="ru")
        self.assertEqual((calls[0]["engine"].name, calls[0]["language"], result["fallback"]), ("large-v3", "ru", "language"))
        calls, result, _ = self.run_transcribe(None, spoken="it")
        self.assertTrue(calls[0]["engine"].cohere)
        self.assertEqual((calls[0]["language"], calls[0]["detect"]), (None, False),
                         "a Cohere non si impone: la riconosce pezzo per pezzo; e non si cerca due volte")
        self.assertEqual(result["language"], "it", "il voto resta l'etichetta della risposta")
        calls, result, _ = self.run_transcribe(None, spoken=None)
        self.assertTrue(calls[0]["engine"].cohere)
        self.assertIsNone(calls[0]["language"], "nessun voto sicuro: la riconosce Cohere")

    def test_without_cohere_installed_whisper_does_it(self) -> None:
        calls, result, _ = self.run_transcribe("it", installed=False)
        self.assertEqual(calls[0]["engine"].name, "large-v3")
        self.assertEqual(result["fallback"], "not_installed")

    def test_a_cohere_error_redoes_the_lesson_with_whisper(self) -> None:
        calls, result, _ = self.run_transcribe("it", cohere_fails=True)
        self.assertEqual([c["engine"].name for c in calls], ["cohere-transcribe-2", "large-v3"])
        self.assertEqual(calls[1]["prompt"], "Fichte", "Whisper il vocabolario lo legge")
        self.assertEqual((result["engine_used"], result["fallback"], result["model_used"]), ("whisperx", "error", "large-v3"))


class WindowsChannelTest(unittest.TestCase):
    """Il bug del 9/12 sul PC: un thread che legge stdin blocca su Windows il caricamento delle DLL."""

    def test_no_thread_in_the_worker(self) -> None:
        source = Path(cw.__file__).read_text(encoding="utf-8")
        self.assertNotIn("import threading", source)
        self.assertNotIn("Thread(", source)

    def test_an_empty_file_is_an_empty_transcription(self) -> None:
        import tempfile

        worker = cw.Worker()
        worker.model = object()
        with tempfile.NamedTemporaryFile(suffix=".f32", delete=False) as empty:
            path = empty.name
        try:
            self.assertEqual(worker.transcribe("x", path, "it", "clean", 4), [])
        finally:
            Path(path).unlink()

    def test_the_cancel_file_cancels(self) -> None:
        import tempfile

        worker = cw.Worker()
        with tempfile.TemporaryDirectory() as folder:
            worker.cancel_path = str(Path(folder) / "x.cancel")
            worker.check("x")
            Path(worker.cancel_path).touch()
            with self.assertRaises(cw.Cancelled):
                worker.check("x")


class EmptyAudioTest(StateMixin, unittest.TestCase):
    def test_zero_samples_give_an_empty_transcription(self) -> None:
        server.STATE.update(name="cohere-transcribe-2", compute_type="bfloat16", batch_size=8, device="cuda")
        called = mock.Mock()
        with mock.patch.dict(sys.modules, {"whisperx": types.ModuleType("whisperx"),
                                           "whisperx.audio": types.SimpleNamespace(SAMPLE_RATE=16000)}), \
                mock.patch.object(server, "load_audio", return_value=[]), \
                mock.patch.object(server, "probe_duration", return_value=0.0), \
                mock.patch.object(server, "replan_for_job"), \
                mock.patch.object(server, "cohere_installed", return_value=True), \
                mock.patch.object(server, "spoken_language", return_value=None), \
                mock.patch.object(server, "transcribe_audio", called), \
                mock.patch.object(server.log, "info"):
            result = server._transcribe("vuoto.m4a", "it", server.JobProgress())
        called.assert_not_called()
        self.assertEqual((result["segments"], result["text"], result["language"]), ([], "", "it"))


class SecondPcRunTest(StateMixin, unittest.TestCase):
    """I rilievi della seconda prova sul PC (9/12)."""

    def test_a_run_of_tiny_identical_segments_keeps_one(self) -> None:
        loop = [{"start": 5880.0 + i * 0.25, "end": 5880.14 + i * 0.25, "text": "Corri!", "words": []} for i in range(130)]
        speech = [{"start": 6000.0, "end": 6004.0, "text": "Poi siamo andati al mare.", "words": []}]
        kept, dropped = server.drop_hallucinations(loop + speech)
        self.assertEqual([s["text"] for s in kept], ["Corri!", "Poi siamo andati al mare."])
        self.assertEqual(dropped.get("giri"), 1)

    def test_shouted_repetitions_stay(self) -> None:
        shouts = [{"start": i * 0.5, "end": i * 0.5 + 0.33, "text": "No!", "words": []} for i in range(3)]
        kept, _ = server.drop_hallucinations(shouts)
        self.assertEqual(len(kept), 3, "un terzo di secondo per «No!» e' parlato vero")

    def test_two_identical_tiny_segments_are_not_a_loop(self) -> None:
        pair = [{"start": i * 0.2, "end": i * 0.2 + 0.1, "text": "Sì.", "words": []} for i in range(2)]
        self.assertEqual(len(server._collapse_runs(pair, {"giri": 0})), 2)

    def test_the_label_comes_from_the_text(self) -> None:
        italian = [{"text": "Allora oggi parliamo di Kant e della critica, che non e' una cosa semplice ma ci proviamo."}] * 4
        english = [{"text": "So what we have to do is to read the text and then we talk about it with the class."}] * 4
        self.assertEqual(server.text_language(italian * 2 + english), "it")
        self.assertEqual(server.text_language(english * 3), "en")
        self.assertEqual(server.text_language([{"text": "你好世界，我们今天学习。"}]), "zh")
        self.assertEqual(server.text_language([{"text": "こんにちは、今日は勉強します。"}]), "ja")
        self.assertIsNone(server.text_language([{"text": "Ciao."}]), "troppo poco per dirlo")
        self.assertIsNone(server.text_language([]))

    def test_cohere_never_batches_more_than_twelve(self) -> None:
        tunables = server.tunables_of(dict(config.DEFAULTS, model="cohere-transcribe-2", batch_size=16, vram_mode="manual", vram_gb=24.0))
        plan = server.decide_vram(tunables, "cuda", {"name": "x", "total_gb": 24.0})
        self.assertEqual(plan["batch_size"], server.COHERE_BATCH_MAX)
        whisper = server.decide_vram(server.tunables_of(dict(config.DEFAULTS, batch_size=16, vram_mode="manual", vram_gb=24.0)),
                                     "cuda", {"name": "x", "total_gb": 24.0})
        self.assertEqual(whisper["batch_size"], 16, "Whisper resta com'era")


class ReferenceToolTest(unittest.TestCase):
    """`tools/riferimenti_tempi.py` (P-38a): finestre nelle pause e silenzi in testa."""

    def setUp(self) -> None:
        sys.path.insert(0, str(HERE / "tools"))
        import riferimenti_tempi

        self.tool = riferimenti_tempi

    def test_windows_end_in_the_quietest_place_and_never_exceed_30_s(self) -> None:
        import numpy

        db = numpy.full(1000, -20.0, dtype=numpy.float32)  # 100 s di voce
        db[250] = -80.0  # una pausa a 25 s
        windows = self.tool.pause_cuts(db, 100.0)
        self.assertEqual(windows[0], (0.0, 25.0))
        self.assertTrue(all(end - start <= 30.0 for start, end in windows))
        self.assertEqual(windows[-1][1], 100.0)

    def test_speech_after_a_real_silence(self) -> None:
        import numpy

        db = numpy.full(400, -20.0, dtype=numpy.float32)
        db[100:170] = -90.0  # 7 s di silenzio, poi voce a 17 s
        db[300:330] = -90.0  # 3 s: troppo corto
        self.assertEqual(self.tool.silence_onsets(db, -70.0, -40.0), [17.0])

    def test_words_are_prepared_like_the_processor(self) -> None:
        self.assertEqual(self.tool.normalized("Perché"), "perché")
        self.assertEqual(self.tool.normalized("ﬁne"), "fine")


class TimingsToolTest(unittest.TestCase):
    """`tools/timings.py`: si confrontano solo le parole uguali nello stesso ordine."""

    def test_pairs_and_summary(self) -> None:
        sys.path.insert(0, str(HERE / "tools"))
        import timings

        cohere = [
            {"words": [{"word": "Oggi", "start": 1.0, "end": 1.3}, {"word": "Kant.", "start": 1.3, "end": 1.8}]},
            {"words": [{"word": "nel", "start": 5.0, "end": 5.2}, {"word": "1781", "start": None, "end": None}]},
        ]
        aligned = [
            {"words": [{"word": "Oggi", "start": 1.1, "end": 1.3}, {"word": "Kant.", "start": 1.35, "end": 2.3}]},
            {"words": [{"word": "nel", "start": 5.0, "end": 5.2}, {"word": "mille", "start": 5.3, "end": 5.6}]},
        ]
        matched = timings.pairs(cohere, aligned)
        self.assertEqual([m[0] for m in matched], ["Oggi", "Kant."], "il secondo segmento ha parole diverse: non si confronta")
        report = timings.summary(matched)
        self.assertEqual(report["words"], 2)
        self.assertEqual(report["end"]["max_s"], 0.5)
        self.assertEqual(report["end"]["visible_share"], 0.5)
        self.assertEqual(timings.summary([]), {"words": 0})


class SpeedTest(StateMixin, unittest.TestCase):
    def setUp(self) -> None:
        super().setUp()
        self._speeds = server.STATE.get("speeds")
        server.STATE["speeds"] = {}

    def tearDown(self) -> None:
        server.STATE["speeds"] = self._speeds or {}
        super().tearDown()

    def test_speeds_are_kept_per_engine(self) -> None:
        server.record_speed(server.speed_key("cuda", True), 3600, 60)
        self.assertEqual(server.recent_speed("cohere:cuda"), 60.0)
        self.assertEqual(server.recent_speed("cuda"), server.DEFAULT_SPEED["cuda"], "Whisper non prende i numeri di Cohere")
        self.assertEqual(server.recent_speed(server.speed_key("cpu", True)), server.DEFAULT_SPEED["cohere:cpu"])


class ReviewFixesTest(StateMixin, unittest.TestCase):
    """Le correzioni della revisione del 9/12."""

    def test_window_durations_add_up_to_the_window(self) -> None:
        durations = cw.window_durations([29.99, 29.99, 10.0], 70.0)
        self.assertAlmostEqual(sum(durations), 70.0, places=6)
        self.assertEqual(cw.window_durations([], 10.0), [])

    def test_stale_temp_files_go_away(self) -> None:
        import os
        import tempfile

        with tempfile.TemporaryDirectory() as folder:
            old = Path(folder) / f"{ce.TEMP_PREFIX}vecchio.f32"
            new = Path(folder) / f"{ce.TEMP_PREFIX}nuovo.f32"
            other = Path(folder) / "altro.f32"
            for path in (old, new, other):
                path.write_bytes(b"x")
            os.utime(old, (1000, 1000))
            os.utime(other, (1000, 1000))
            self.assertEqual(ce.sweep_temp(Path(folder)), 1)
            self.assertFalse(old.exists())
            self.assertTrue(new.exists() and other.exists())

    def test_cjk_without_a_language_has_no_spaces(self) -> None:
        segments = ce.segments_from_rows([row(0, 5, "你好世界。", [["你好", 0.1, 0.5], ["世界。", 0.5, 1.0]])], None)
        self.assertEqual(segments[0]["text"], "你好世界。")

    def test_without_a_sure_language_cohere_never_gets_english(self) -> None:
        """Il bug 2: i pezzi dopo il primo e la risposta diventavano «en»."""
        seen: list = []

        class Model:
            def transcribe(self, audio, batch_size=1, language=None, progress_callback=None, **_):
                seen.append(language)
                return {"segments": [{"start": 0.0, "end": 1.0, "text": "Ciao.", "words": []}], "language": language}

        class Cohere(server.Engine):
            def __init__(self) -> None:
                super().__init__("cohere-transcribe-2")

            def needs_load(self) -> bool:
                return False

            def main_model(self):
                return Model()

        import numpy

        audio = numpy.full(16000 * 60 * 25, 0.1, dtype=numpy.float32)
        server.STATE.update(device="cuda", batch_size=4)
        with mock.patch.object(server, "spoken_language", return_value=None), mock.patch.object(server.log, "info"):
            result = server.transcribe_audio(audio, 16000, None, server.JobProgress(), Cohere(), max_minutes=10, detect=False)
        self.assertEqual(set(seen), {None}, "nessun pezzo riceve «en»")
        self.assertIsNone(result["language"], "decide _transcribe, con la lingua piu' probabile")
        self.assertIsNone(result["alignment"], "senza lingua niente allineamento")

    def test_the_guess_labels_the_answer(self) -> None:
        engine = server.Engine("cohere-transcribe-2")
        progress = server.JobProgress()
        guess: dict = {}
        votes = iter([("it", 0.4), ("it", 0.5), ("es", 0.45)])
        with mock.patch.object(server, "speech_windows", return_value=[0.0, 30.0, 60.0]), \
                mock.patch.object(engine, "language_vote", side_effect=lambda _audio: next(votes)), \
                mock.patch.object(server.log, "info"):
            import numpy

            source = server.LoadedAudio(numpy.zeros(16000 * 90, dtype=numpy.float32), 16000)
            self.assertIsNone(server.spoken_language(source, 0.02, engine, progress, guess=guess))
        self.assertEqual(guess, {"language": "it"})

    def test_cohere_that_does_not_fit_goes_to_the_processor(self) -> None:
        engine = server.Engine("cohere-transcribe-2")
        engine.fits = False
        server.STATE["device"] = "cuda"
        with self.assertRaises(ce.CohereOutOfMemory) as caught:
            engine.main_model()
        self.assertTrue(server.is_oom(caught.exception), "run_job lo tratta come una scheda piena: processore")

    def test_only_cohere_errors_fall_back(self) -> None:
        def boom(*_args, **_kwargs):
            raise ValueError("un errore nostro, dopo la trascrizione")

        routing = RoutingTest("test_italian_goes_to_cohere_clean_without_the_vocabulary")
        routing.setUp()
        try:
            with mock.patch.object(server, "transcribe_audio", boom), self.assertRaises(ValueError):
                with mock.patch.dict(sys.modules, {"whisperx": types.ModuleType("whisperx"),
                                                   "whisperx.audio": types.SimpleNamespace(SAMPLE_RATE=16000)}), \
                        mock.patch.object(server, "load_audio", return_value=[0.0] * 16000), \
                        mock.patch.object(server, "probe_duration", return_value=1.0), \
                        mock.patch.object(server, "replan_for_job"), \
                        mock.patch.object(server, "cohere_installed", return_value=True), \
                        mock.patch.object(server.log, "info"), mock.patch.object(server.log, "warning"):
                    server._transcribe("x.m4a", "it", server.JobProgress())
        finally:
            routing.tearDown()

    def test_adoption_runs_inside_configure(self) -> None:
        """Il bug 1: il companion vero parte da tray.py, che chiama solo configure."""
        import tempfile

        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_text(json.dumps({"model": "medium"}), encoding="utf-8")
            settings = dict(config.load(path), device="cpu")
            with mock.patch.object(ce, "installed", return_value=True), mock.patch.object(server.archive, "open_archive"), \
                    mock.patch.object(server.log, "info"):
                resolved = server.configure(settings, path)
            stored = json.loads(path.read_text(encoding="utf-8"))
        self.assertEqual(resolved["model"], ce.COHERE_MODEL)
        self.assertEqual((stored["model"], stored["whisper_model"], stored["cohere_adopted"]), (ce.COHERE_MODEL, "medium", True))

    def test_no_aligner_in_the_cohere_budget(self) -> None:
        server.STATE["tunables"] = dict(server.STATE["tunables"], cohere_realign=False)
        without = server.plan_vram("cohere-transcribe-2", "", 16, 8.0)
        self.assertEqual(without["breakdown"]["align"], 0.0)
        server.STATE["tunables"] = dict(server.STATE["tunables"], cohere_realign=True)
        self.assertEqual(server.plan_vram("cohere-transcribe-2", "", 16, 8.0)["breakdown"]["align"], server.ALIGN_GB)
        self.assertEqual(server.plan_vram("large-v3", "float16", 16, 12.0)["breakdown"]["align"], server.ALIGN_GB)


class HealthTest(StateMixin, unittest.TestCase):
    def test_engines_and_features(self) -> None:
        with mock.patch.object(server, "cohere_installed", return_value=True), \
                mock.patch.object(server, "whisper_cached", return_value=False):
            data = server.health()
        self.assertIn("cohere", data["features"])
        self.assertIn("transcript_mode", data["features"])
        self.assertEqual(data["engines"], {"cohere": True, "whisper": "large-v3", "whisper_ready": False})
        self.assertEqual(data["transcript_mode"], "clean")
        json.dumps(data)


if __name__ == "__main__":
    unittest.main()
