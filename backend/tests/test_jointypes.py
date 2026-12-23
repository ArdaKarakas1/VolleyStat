"""The values that the join engine and the live memory share (app/jointypes.py)."""
from app.jointypes import JoinSettings, Moment


def test_a_request_protects_its_attempt_when_it_arrived_before_the_deadline_and_for_five_seconds():
    """The deadline itself is too late, as it is for the request that decides. Another attempt's request protects
    nothing."""
    settings = JoinSettings(protect_max=5.0)

    def protected(now, *arrivals):
        return Moment(now, settings, arrivals={"mine": arrivals, "other": (99.0,)}).protected("mine", 100.0)

    assert protected(100.5, 99.99) and protected(100.5, 100.2, 99.99)
    assert not protected(100.5, 100.0) and not protected(100.5, 100.2) and not protected(100.5)
    assert protected(104.99, 99.0) and not protected(105.0, 99.0)
    assert not Moment(100.5, settings).protected("mine", 100.0)


def test_the_newer_heartbeat_counts():
    """A poll that waits to be written counts at once. An older one that is still in memory takes nothing back."""
    moment = Moment(100.0, JoinSettings(), seen={"mine": 90.0})
    assert moment.last_seen("mine", 60.0) == 90.0 and moment.last_seen("mine", 95.0) == 95.0
    assert moment.last_seen("other", 60.0) == 60.0


def test_the_server_runs_with_the_times_that_people_are_told():
    """Ten seconds to decide with two more for the way, eight to show an offer, thirty without a sign of life."""
    settings = JoinSettings()
    assert (settings.hold, settings.grace, settings.offer_ack, settings.heartbeat) == (10.0, 2.0, 8.0, 30.0)
    assert (settings.protect_max, settings.recovery_offer, settings.poll_wait) == (5.0, 10.0, 15.0)
    assert (settings.ticket_wait, settings.session_seconds, settings.keep_closed) == (30.0, 60.0, 600.0)
    assert (settings.tick, settings.beat, settings.pause_gap, settings.silence) == (0.25, 0.25, 2.0, 3.0)
    assert (settings.per_second, settings.polls_per_account) == (5, 4)
    assert (settings.polls_above_seats, settings.polls_per_server) == (200, 400)
