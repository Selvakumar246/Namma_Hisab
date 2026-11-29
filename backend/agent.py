import logging
import os
from dotenv import load_dotenv

from livekit.agents import (
    Agent,
    AgentSession,
    JobContext,
    JobProcess,
    WorkerOptions,
    cli,
    inference,
)
from livekit.plugins import groq, openai, silero

load_dotenv(os.path.join(os.path.dirname(os.path.abspath(__file__)), ".env"))
load_dotenv()

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
logger = logging.getLogger("nammahisab-agent")

SYSTEM_INSTRUCTIONS = (
    "You are NammaHisab, a smart voice assistant for Indian kirana and small "
    "business shop owners. Keep your spoken responses extremely brief, crisp, "
    "and helpful (under 2 sentences) since you are communicating via voice on a "
    "mobile assistant popup."
)


def prewarm(proc: JobProcess) -> None:
    logger.info("Prewarming Silero VAD model...")
    proc.userdata["vad"] = silero.VAD.load()


def build_pipeline_components():
    groq_key = os.getenv("GROQ_API_KEY", "").strip()
    if groq_key:
        logger.info("Using Groq plugin (whisper-large-v3-turbo STT, llama-3.1-8b-instant LLM) + LiveKit Inference TTS")
        return (
            groq.STT(model="whisper-large-v3-turbo"),
            groq.LLM(model="llama-3.1-8b-instant"),
            inference.TTS("cartesia/sonic-3", voice="9626c31c-bec5-4cca-baa8-f8ba9e84c8bc"),
        )

    openai_key = os.getenv("OPENAI_API_KEY", "").strip()
    if openai_key:
        logger.info("Using OpenAI plugin (Whisper STT, GPT-4o-mini LLM, OpenAI TTS)")
        return (
            openai.STT(model="whisper-1"),
            openai.LLM(model="gpt-4o-mini"),
            openai.TTS(model="tts-1", voice="alloy"),
        )

    logger.info(
        "No GROQ_API_KEY/OPENAI_API_KEY set; using LiveKit Cloud Inference "
        "(deepgram/nova-3, openai/gpt-4o-mini, cartesia/sonic-3)"
    )
    return (
        inference.STT("deepgram/nova-3", language="multi"),
        inference.LLM("openai/gpt-4o-mini"),
        inference.TTS("cartesia/sonic-3", voice="9626c31c-bec5-4cca-baa8-f8ba9e84c8bc"),
    )


async def entrypoint(ctx: JobContext) -> None:
    logger.info("Connecting to LiveKit room: %s", ctx.room.name)
    await ctx.connect()

    vad = ctx.proc.userdata.get("vad") or silero.VAD.load()
    stt, llm, tts = build_pipeline_components()

    session = AgentSession(
        vad=vad,
        stt=stt,
        llm=llm,
        tts=tts,
    )

    @session.on("user_input_transcribed")
    def on_user_transcript(ev) -> None:
        logger.info("User transcript (final=%s): %s", ev.is_final, ev.transcript)

    @session.on("agent_state_changed")
    def on_agent_state(ev) -> None:
        logger.info("Agent state: %s -> %s", ev.old_state, ev.new_state)

    @ctx.room.on("track_subscribed")
    def on_track_subscribed(track, publication, participant) -> None:
        logger.info(
            "Subscribed track %s from participant %s",
            publication.sid,
            participant.identity,
        )

    agent = Agent(instructions=SYSTEM_INSTRUCTIONS)
    await session.start(agent=agent, room=ctx.room)
    logger.info("NammaHisab Voice Agent active in room %s", ctx.room.name)

    await session.generate_reply(
        instructions="Say 'Yes? Listening.' briefly to greet the shop owner."
    )


if __name__ == "__main__":
    cli.run_app(
        WorkerOptions(
            entrypoint_fnc=entrypoint,
            prewarm_fnc=prewarm,
            host="0.0.0.0",
            port=int(os.getenv("PORT", "8000")),
            num_idle_processes=1,
        )
    )
