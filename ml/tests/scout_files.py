"""A small generator of Data Volley scout files for the tests.

Every match, code, time and name is made up here. No line comes from a real scout file. A test changes
a line of a match that is right and looks at what the reader says about it.
"""
import random

from volleystat_ml import scout

SIDES = {"H": scout.HOME, "A": scout.AWAY}
MARK = {"H": "*", "A": "a"}
# Names that must never come out again. The first one holds the byte 0x85, a line end for Python, in the
# Windows code pages.
NAMES = ("Zorlu\u2026 Yelken", "KUMSAL GEZER", "Fener Adas\u0131", "Bora T\u00fcrk\u00e7e", "Hakem Dalga", "Rüzgâr Salonu")


def line(code, set_number, second="", video="1"):
    """One line of the scout section: 27 fields, the last one empty."""
    fields = [""] * 27
    fields[0], fields[7], fields[8], fields[9], fields[10] = code, "20.15.00", str(set_number), "1", "6"
    fields[11], fields[12] = ("" if second == "" else video), str(second)
    fields[14:26] = [str(number) for number in range(1, 13)]
    return ";".join(fields)


class Match:
    """A made-up match. `rallies` tells where the lines of each rally are and what the reader must find."""

    def __init__(self, *sets, seed=7, timed=True, start=40):
        """`sets` holds the winners of the points of each set, such as "HHA"."""
        self.sets, self.timed = sets, timed
        self.lines, self.rallies = [], []
        self.table = [(letters.count("H"), letters.count("A")) for letters in sets]
        self.names = NAMES
        chance = random.Random(seed)
        second = start
        for number, letters in enumerate(sets, start=1):
            for code in ("*P05>LUp", "*z1>LUp", "aP07>LUp", "az6>LUp"):
                self.lines.append(line(code, number))
            server, home, away = "HA"[number % 2 - 1], 0, 0
            for letter in letters:
                rally = {"set": number, "serve": len(self.lines), "start": second, "server": SIDES[server], "winner": SIDES[letter]}
                self._add(f"{MARK[server]}{chance.randint(1, 20):02d}SM-~~~15A", number, second)
                other = "A" if server == "H" else "H"
                for touch in range(chance.randint(0, 12)):
                    second += chance.choice((0, 1, 2))
                    who = MARK[other if touch // 3 % 2 == 0 else server]
                    self._add(f"{who}{chance.randint(1, 20):02d}{'REA'[touch % 3]}Q+", number, second)
                rally["last"] = second
                self._add(f"{MARK['A' if letter == 'H' else 'H']}$$&H=", number, second)
                second += chance.randint(3, 8)
                home, away = home + (letter == "H"), away + (letter == "A")
                rally.update(point=len(self.lines), written=second, home=home, away=away)
                self._add(f"{MARK[letter]}p{home:02d}:{away:02d}", number, second)
                self._add(f"{MARK[letter]}z3", number, second)
                self.rallies.append(rally)
                second += chance.randint(9, 45)
                server = letter
            self._add(f"**{number}set", number + 1, second)
            second += 170

    def _add(self, code, number, second):
        self.lines.append(line(code, number, second if self.timed else ""))

    def change(self, index, **fields):
        """Change the fields code, set_number, video or second of one line of the scout section."""
        parts = self.lines[index].split(";")
        for name, value in fields.items():
            parts[{"code": 0, "set_number": 8, "video": 11, "second": 12}[name]] = str(value)
        self.lines[index] = ";".join(parts)

    def head(self):
        one, two, three, four, five, hall = self.names
        rows = [f" {home}-{away} " if home + away else "" for home, away in self.table]
        return ["[3DATAVOLLEYSCOUT]", "FILEFORMAT: 2.0", f"GENERATOR-NAM: {five}", "[3MATCH]", f"01/02/2026;20.00.00;;{hall};;", "[3TEAMS]",
                f"1;{one};3;{two};{three};", f"2;{three};0;{four};{five};", "[3MORE]", f";;;{hall};{five};", "[3COMMENTS]", f"{two};;;;",
                "[3SET]", *(f"True;8-7;16-14;21-18;{final};25;" for final in rows), "[3PLAYERS-H]", f"0;5;5;1;1;;;;{two};{one};", "[3PLAYERS-V]",
                f"1;7;7;1;1;;;;{four};{three};", "[3VIDEO]", f"Camera0=C:\\{one}\\{two}.mp4", "[3SCOUT]"]

    def number(self, index):
        """The number that a line of the scout section has in the file."""
        return len(self.head()) + index + 1

    def text(self):
        return "\n".join([*self.head(), *self.lines, ""])

    def data(self, encoding="cp1254", newline="\r\n"):
        return self.text().replace("\n", newline).encode(encoding)


def sequence(home, away):
    """The winners of the points of a set with this final score: level up to the score of the loser."""
    winner, loser, high, low = ("H", "A", home, away) if home > away else ("A", "H", away, home)
    return (loser + winner) * low + winner * (high - low)


def full_match(**options):
    """HOME wins 25-20, 23-25, 25-17, 19-25 and 15-12: 206 rallies."""
    return Match(*(sequence(*score) for score in ((25, 20), (23, 25), (25, 17), (19, 25), (15, 12))), **options)
