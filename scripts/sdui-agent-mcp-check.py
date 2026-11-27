#!/usr/bin/env python3
# /// script
# dependencies = ["mcp==1.26.0"]
# ///
"""Run with uv run scripts/sdui-agent-mcp-check.py --url URL --token-file PATH; discovery only."""
import argparse
import asyncio
import json
from pathlib import Path
import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamablehttp_client

async def main(args):
    token = Path(args.token_file).read_text().strip()
    def client_factory(headers=None, timeout=None, auth=None):
        return httpx.AsyncClient(headers=headers, timeout=timeout, auth=auth, trust_env=False)
    async with streamablehttp_client(args.url, headers={'Authorization': 'Bearer '+token},
                                    httpx_client_factory=client_factory) as (read, write, _):
        async with ClientSession(read, write) as session:
            info = await session.initialize()
            print('MCP initialized:', info.protocolVersion)
            tools = await session.list_tools()
            print('Tools:', ', '.join(t.name for t in tools.tools))
            expected = {'nexus_guide', 'nexus_discover', 'nexus_read', 'nexus_execute'}
            assert {t.name for t in tools.tools} == expected, 'Unexpected MCP discovery surface'
            async def call(name, arguments):
                result = await session.call_tool(name, arguments)
                if result.isError:
                    raise RuntimeError(result.model_dump_json())
                return result.structuredContent or json.loads(next(c.text for c in result.content if c.type == 'text'))
            await call('nexus_guide', {'topic': 'overview'})
            catalog = await call('nexus_discover', {})
            print('Groups:', json.dumps(catalog['groups'], ensure_ascii=False))
            contract = await call('nexus_discover', {'name': 'list_devices'})
            assert contract['callVia'] == 'nexus_read'
            assert contract['invocationTemplate'] == {'name': 'nexus_read', 'arguments': {'operation': 'list_devices', 'arguments': {}}}
            data = await call('nexus_read', {'operation': 'list_devices', 'arguments': {}})
            print(json.dumps(data, ensure_ascii=False, indent=2))
            print('PASS: MCP SDK initialization, progressive discovery, operation contract and device query')

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--url', required=True, help='Current environment MCP HTTPS/HTTP endpoint')
    p.add_argument('--token-file', required=True, help='Local file containing the current environment token')
    asyncio.run(main(p.parse_args()))
