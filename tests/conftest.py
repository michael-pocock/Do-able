"""Shared fixtures."""

from __future__ import annotations

import uuid

import pytest

from custom_components.doable.db import Database


@pytest.fixture(autouse=True)
def auto_enable_custom_integrations(enable_custom_integrations):
    """Let Home Assistant load custom_components/doable."""
    return


@pytest.fixture
def db(tmp_path):
    database = Database(str(tmp_path / "doable.db"))
    yield database
    database.close()


def new_id() -> str:
    return str(uuid.uuid4())
