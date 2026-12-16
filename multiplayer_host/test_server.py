import asyncio
import json
import unittest

from server import MultiplayerRoomServer


class MultiplayerRoomServerTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.state = MultiplayerRoomServer(start_delay_ms=5_000)
        self.server = await asyncio.start_server(self.state.handle_connection, "127.0.0.1", 0)
        self.port = self.server.sockets[0].getsockname()[1]
        self.host_reader, self.host_writer = await asyncio.open_connection("127.0.0.1", self.port)
        await self.send(self.host_writer, {"type": "create_room", "player_name": "Host"})
        created = await self.receive(self.host_reader)
        self.room_code = created["room_code"]
        # Creating the room also queues an initial room_state for the host.
        await self.receive(self.host_reader)
        self.guest_reader, self.guest_writer = await asyncio.open_connection("127.0.0.1", self.port)
        await self.send(self.guest_writer, {
            "type": "join_room", "player_name": "Guest", "room_code": self.room_code
        })
        await self.receive(self.host_reader)
        await self.receive(self.guest_reader)

    async def asyncTearDown(self):
        for writer in (getattr(self, "host_writer", None), getattr(self, "guest_writer", None), getattr(self, "late_writer", None)):
            if writer:
                writer.close()
                try:
                    await writer.wait_closed()
                except (ConnectionError, OSError):
                    pass
        self.server.close()
        await self.server.wait_closed()

    async def send(self, writer, message):
        writer.write((json.dumps(message) + "\n").encode())
        await writer.drain()

    async def receive(self, reader):
        return json.loads(await asyncio.wait_for(reader.readline(), 2))

    async def test_host_selects_song_and_start_requires_everyone_ready(self):
        song = {"key": "youtube:abcdefghijk", "title": "Test", "kind": "youtube",
                "video_id": "abcdefghijk", "url": "https://youtu.be/abcdefghijk",
                "start_seconds": 0}
        await self.send(self.host_writer, {"type": "select_song", "song": song, "difficulty": "HARD"})
        host_state = await self.receive(self.host_reader)
        guest_state = await self.receive(self.guest_reader)
        self.assertEqual("HARD", host_state["difficulty"])
        self.assertEqual(song["key"], guest_state["song"]["key"])

        await self.send(self.host_writer, {"type": "ready", "ready": True, "song_key": song["key"]})
        await self.receive(self.host_reader)
        await self.receive(self.guest_reader)
        await self.send(self.host_writer, {"type": "start_battle"})
        denied = await self.receive(self.host_reader)
        self.assertEqual("error", denied["type"])

        await self.send(self.guest_writer, {"type": "ready", "ready": True, "song_key": song["key"]})
        await self.receive(self.host_reader)
        await self.receive(self.guest_reader)
        await self.send(self.host_writer, {"type": "start_battle"})
        host_start = await self.receive(self.host_reader)
        guest_start = await self.receive(self.guest_reader)
        self.assertEqual("battle_start", host_start["type"])
        self.assertEqual(guest_start["round_id"], host_start["round_id"])
        self.assertEqual(5_000, host_start["start_delay_ms"])

    async def test_finish_results_are_ranked_by_total_score(self):
        self.state.phase = "playing"
        self.state.song = {"key": "local:test", "title": "Test", "kind": "local"}
        for player in self.state.players.values():
            player.ready = True
        await self.send(self.guest_writer, {
            "type": "finish_battle", "score": 1500, "accuracy": 99, "max_combo": 10,
            "hits": 10, "misses": 0, "grade": "S"
        })
        await self.send(self.host_writer, {
            "type": "finish_battle", "score": 2400, "accuracy": 95, "max_combo": 20,
            "hits": 10, "misses": 1, "grade": "A"
        })
        host_results = await self.receive(self.host_reader)
        guest_results = await self.receive(self.guest_reader)
        self.assertEqual("battle_results", host_results["type"])
        self.assertEqual(guest_results["results"], host_results["results"])
        self.assertEqual(["Host", "Guest"], [r["player_name"] for r in host_results["results"]])


    async def test_same_song_difficulty_change_requires_ready_confirmation(self):
        song = {
            "key": "youtube:abcdefghijk",
            "title": "Test",
            "kind": "youtube",
            "video_id": "abcdefghijk",
        }
        await self.send(self.host_writer, {
            "type": "select_song", "song": song, "difficulty": "NORMAL"
        })
        await self.receive(self.host_reader)
        await self.receive(self.guest_reader)
        for writer in (self.host_writer, self.guest_writer):
            await self.send(writer, {"type": "ready", "ready": True, "song_key": song["key"]})
            await self.receive(self.host_reader)
            await self.receive(self.guest_reader)
        await self.send(self.host_writer, {
            "type": "select_song", "song": song, "difficulty": "HARD"
        })
        host_state = await self.receive(self.host_reader)
        guest_state = await self.receive(self.guest_reader)
        self.assertEqual("HARD", host_state["difficulty"])
        self.assertTrue(all(not player["ready"] for player in host_state["players"]))
        self.assertTrue(all(not player["ready"] for player in guest_state["players"]))

    async def test_joining_during_battle_is_rejected_and_cannot_block_results(self):
        self.state.phase = "playing"
        self.state.song = {"key": "local:test", "title": "Test", "kind": "local"}

        self.late_reader, self.late_writer = await asyncio.open_connection("127.0.0.1", self.port)
        await self.send(self.late_writer, {
            "type": "join_room", "player_name": "Late", "room_code": self.room_code
        })
        denied = await self.receive(self.late_reader)
        self.assertEqual("error", denied["type"])
        self.assertIn("battle is active", denied["message"].lower())
        self.assertEqual(2, len(self.state.players))

        await self.send(self.host_writer, {"type": "finish_battle", "score": 100})
        await self.send(self.guest_writer, {"type": "finish_battle", "score": 200})
        results = await self.receive(self.host_reader)
        self.assertEqual("battle_results", results["type"])
        self.assertEqual(["Guest", "Host"], [r["player_name"] for r in results["results"]])

    async def test_existing_host_connection_cannot_join_and_demote_itself(self):
        await self.send(self.host_writer, {
            "type": "join_room", "player_name": "Imposter", "room_code": self.room_code
        })
        denied = await self.receive(self.host_reader)
        self.assertEqual("error", denied["type"])
        self.assertIn("already in a room", denied["message"].lower())
        self.assertTrue(self.state.players[self.state.host_id].host)
        self.assertEqual("Host", self.state.players[self.state.host_id].name)

    async def test_non_host_cannot_select_song_or_start(self):
        await self.send(self.guest_writer, {
            "type": "select_song",
            "song": {"key": "local:a", "title": "A", "kind": "local"}
        })
        denied = await self.receive(self.guest_reader)
        self.assertEqual("error", denied["type"])


if __name__ == "__main__":
    unittest.main()
