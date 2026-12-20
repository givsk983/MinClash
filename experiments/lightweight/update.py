"""Host transaction runner. The injected service owns session checks and TUN operations."""
from dataclasses import replace
from secrets import token_hex
from contextlib import contextmanager
import os

from .store import valid


class Update:
    def __init__(self, store, service):
        self.store = store
        self.service = service

    def query(self, transaction):
        """Read a committed snapshot even while another process holds the update lock."""
        state = self.store.read()
        if not valid(transaction) or state.transaction != transaction:
            raise ValueError("stale transaction")
        return state

    @contextmanager
    def lock(self):
        with (self.store.root / "update.lock").open("a+b") as stream:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(stream.fileno(), msvcrt.LK_LOCK, 1)
            else:
                import fcntl
                fcntl.flock(stream, fcntl.LOCK_EX)
            # Closing the non-inheritable descriptor also releases it on exceptions.
            yield

    def prepare(self, payload, expected, *, retry=False):
        with self.lock():
            state = self.store.read()
            if state.candidate == expected:
                return state
            if valid(state.candidate) or expected == state.good or expected == state.failed and not retry:
                raise ValueError("busy, already selected or failed")
            self.store.deploy(payload, expected)
            return self._prepare(state, expected)

    def rollback(self):
        with self.lock():
            state = self.store.read()
            if valid(state.candidate) or not valid(state.previous):
                raise ValueError("no rollback")
            return self._prepare(state, state.previous)

    def cancel(self, transaction):
        with self.lock():
            state = self.store.read()
            if state.transaction != transaction or state.phase != "prepared" or not valid(state.good):
                raise ValueError("no cancellable update")
            state = replace(state, phase="stable", candidate="-", transaction="-", result="none")
            self.store.commit(state)
            return state

    def _prepare(self, state, candidate):
        if not self.store.intact(candidate) or not self.service.compatible(candidate):
            raise ValueError("configuration rejected")
        prepared = replace(state, phase="prepared", candidate=candidate, transaction=token_hex(32),
                           result="none", generation=self.service.generation)
        self.store.commit(prepared)
        return prepared

    def apply(self, transaction, *, start=False, defer=False):
        with self.lock():
            state = self.query(transaction)
            if state.phase != "prepared":
                return state
            service = self.service
            if defer or not service.enabled or not service.wanted or not (start or service.active):
                return state
            generation, session, active = service.generation, service.session, service.active
            if active not in (None, state.good):
                return state
            compatible = self.store.intact(state.candidate) and service.compatible(state.candidate)
            if valid(state.good) and not self.store.intact(state.good):
                raise ValueError("recovery files damaged")
            with service.action:
                if (generation != service.generation or not service.wanted or not service.enabled
                        or active != service.active or session != service.session):
                    return state
                if compatible:
                    if not service.hold():
                        return state
                    state = replace(state, phase="switching", generation=generation, boot=service.boot,
                                    session=session, intent="start")
                    self.store.commit(state)
            if not compatible:
                return self._restore(state, "invalid")
            if not service.stop_and_check():
                return self._restore(state, "invalid")
            if (not service.wanted or not service.enabled or generation != service.generation
                    or not service.start(state.candidate)):
                return self._restore(state, "interrupted")
            state = replace(state, phase="verifying", selected=state.candidate)
            self.store.commit(state)
            return self._verify(state)

    def _verify(self, state):
        service = self.service
        if not service.enabled or not service.wanted or service.generation != state.generation:
            return self._restore(state, "interrupted")
        session = service.session
        result = service.health(state.selected)
        intact = self.store.intact(state.selected)
        with service.action:
            if (not service.enabled or not service.wanted or service.generation != state.generation
                    or service.boot != state.boot or session != service.session):
                reason = "interrupted"
            elif (not intact or service.active != state.selected or session == state.session
                  or result not in ("ok", "offline")):
                reason = "invalid"
            else:
                if result == "offline":
                    state = replace(state, result="offline")
                else:
                    state = replace(state, phase="confirmed", good=state.selected, previous=state.good,
                                    candidate="-", failed="-", result="ok")
                self.store.commit(state)
                return state
        return self._restore(state, reason)

    def _restore(self, state, reason):
        service = self.service
        good = state.good
        if service.active not in (None, good, state.candidate):
            raise ValueError("unrecognized session")
        # Persist the decision before stopping B. A crash or a failed hold must
        # not turn the next recovery into another attempt to confirm B.
        if state.phase in ("switching", "verifying") and state.result != reason:
            state = replace(state, result=reason)
            self.store.commit(state)
        usable = valid(good)
        if service.active and (service.active != good or not service.enabled or not service.wanted):
            if not service.hold() or not service.stop_and_check():
                raise RuntimeError("protected stop incomplete")
        if usable and service.enabled and service.wanted:
            if not service.active:
                usable = self.store.intact(good) and service.compatible(good)
                if usable and service.enabled and service.wanted:
                    usable = service.start(good)
            if usable and service.active:
                usable = service.health(good) in ("ok", "offline")
        if service.active and (not usable or not service.enabled or not service.wanted):
            if not service.hold() or not service.stop_and_check():
                raise RuntimeError("protected stop incomplete")
        restored = replace(state, phase="rollback" if usable else "repair", selected=good,
                           failed=state.candidate, candidate="-", result=reason)
        self.store.commit(restored)
        return restored

    def recover(self):
        with self.lock():
            state = self.store.read()
            if state.phase not in ("switching", "verifying"):
                return state
            service = self.service
            if state.result in ("invalid", "interrupted"):
                return self._restore(state, state.result)
            if state.phase == "verifying" and state.boot == service.boot and service.active == state.selected:
                return self._verify(state)
            return self._restore(state, "interrupted")
