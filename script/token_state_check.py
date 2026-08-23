#!/usr/bin/env python3
"""Snapshot and verify reusable mock-token state around a deployment."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import urllib.request
from pathlib import Path
from typing import Any

ADDRESS_PATTERN = re.compile(r"^0x[0-9a-fA-F]{40}$")
SELECTORS = {
    "name": "0x06fdde03",
    "symbol": "0x95d89b41",
    "decimals": "0x313ce567",
    "total_supply": "0x18160ddd",
    "balance_of": "0x70a08231",
}


class RpcClient:
    def __init__(self, url: str) -> None:
        self.url = url
        self.request_id = 0

    def call(self, method: str, params: list[Any]) -> Any:
        self.request_id += 1
        payload = json.dumps(
            {
                "jsonrpc": "2.0",
                "id": self.request_id,
                "method": method,
                "params": params,
            }
        ).encode()
        request = urllib.request.Request(
            self.url,
            data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(request, timeout=15) as response:
            result = json.load(response)
        if "error" in result:
            raise RuntimeError(f"RPC {method} failed: {result['error']}")
        return result["result"]


def normalize_address(value: str) -> str:
    if not ADDRESS_PATTERN.fullmatch(value):
        raise ValueError(f"Invalid address: {value}")
    return value.lower()


def decode_uint(value: str) -> int:
    return int(value, 16)


def decode_string(value: str) -> str:
    raw = bytes.fromhex(value.removeprefix("0x"))
    if len(raw) < 64:
        raise ValueError("Invalid ABI string response")
    offset = int.from_bytes(raw[:32], "big")
    length = int.from_bytes(raw[offset : offset + 32], "big")
    return raw[offset + 32 : offset + 32 + length].decode("utf-8")


def eth_call(client: RpcClient, contract: str, data: str) -> str:
    return client.call("eth_call", [{"to": contract, "data": data}, "latest"])


def read_token(client: RpcClient, address: str, accounts: list[str]) -> dict[str, Any]:
    address = normalize_address(address)
    code = client.call("eth_getCode", [address, "latest"])
    if code == "0x":
        raise RuntimeError(f"No contract code at {address}")

    balances = {}
    for account in accounts:
        encoded_account = account.removeprefix("0x").rjust(64, "0")
        balances[account] = decode_uint(
            eth_call(client, address, SELECTORS["balance_of"] + encoded_account)
        )

    return {
        "address": address,
        "code_sha256": hashlib.sha256(bytes.fromhex(code.removeprefix("0x"))).hexdigest(),
        "name": decode_string(eth_call(client, address, SELECTORS["name"])),
        "symbol": decode_string(eth_call(client, address, SELECTORS["symbol"])),
        "decimals": decode_uint(eth_call(client, address, SELECTORS["decimals"])),
        "total_supply": decode_uint(eth_call(client, address, SELECTORS["total_supply"])),
        "balances": balances,
    }


def read_state(client: RpcClient, usdc: str, bond: str) -> dict[str, Any]:
    accounts = [normalize_address(item) for item in client.call("eth_accounts", [])]
    if not accounts:
        raise RuntimeError("RPC returned no managed accounts")

    return {
        "chain_id": decode_uint(client.call("eth_chainId", [])),
        "accounts": accounts,
        "tokens": {
            "usdc": read_token(client, usdc, accounts),
            "bond": read_token(client, bond, accounts),
        },
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("snapshot", "verify"))
    parser.add_argument("--rpc-url", required=True)
    parser.add_argument("--usdc", required=True)
    parser.add_argument("--bond", required=True)
    parser.add_argument("--state-file", required=True, type=Path)
    args = parser.parse_args()

    state = read_state(RpcClient(args.rpc_url), args.usdc, args.bond)

    if args.mode == "snapshot":
        args.state_file.write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")
        print(
            "Saved token state: "
            f"chain={state['chain_id']} accounts={len(state['accounts'])} "
            f"usdc={state['tokens']['usdc']['address']} "
            f"bond={state['tokens']['bond']['address']}"
        )
        return

    expected = json.loads(args.state_file.read_text(encoding="utf-8"))
    if state != expected:
        raise RuntimeError("Reusable token address or state changed during deployment")

    print(
        "Verified reusable token state: "
        f"accounts={len(state['accounts'])} "
        f"usdc_supply={state['tokens']['usdc']['total_supply']} "
        f"bond_supply={state['tokens']['bond']['total_supply']}"
    )


if __name__ == "__main__":
    main()
