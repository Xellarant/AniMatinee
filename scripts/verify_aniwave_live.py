"""Require actual passing JUnit cases before cloud accepts a remote live run."""

import argparse
from collections import Counter
import json
from pathlib import Path
import xml.etree.ElementTree as ET


PACKAGE = "org.animatinee.aniwave."
REQUIRED = {
    "AniWaveCatalogLiveTest": {
        "ecchiShelfReturnsTitles", "blueBoxHasItsTitleDescription",
        "aristocratSeasonThreeHasItsTitleDescription", "eroticaShelfReturnsTitles",
        "fullClearingHasItsTitleDescription", "genreFiltersReturnDifferentLists",
        "homeWidgetsReturnTitledItems", "aniListIdSearchFindsDeathNote",
        "ghostEpisodeOneDubListingHonorsLiveAudioFlag", "dubShelfExcludesExplicitZeroDubCounts",
    },
    "AniWaveLivePlaybackTest": {
        "bookmarkReachesMediaAndCaptions[stream title / One Piece 1 sub]",
        "bookmarkReachesMediaAndCaptions[stream episode / One Piece 2 dub]",
        "bookmarkReachesMediaAndCaptions[stream native / One Piece 1 all servers]",
        "bookmarkReachesMediaAndCaptions[bz alias / One Piece 2 sub]",
        "bookmarkReachesMediaAndCaptions[classic / Death Note 1 sub]",
        "bookmarkReachesMediaAndCaptions[season / Solo Leveling 2 episode 1 dub]",
    },
    "AniWaveNetworkCheckTest": {"compareJvmRequests"},
}


def verify(directory):
    result = {}
    for name, required in REQUIRED.items():
        path = Path(directory) / ("TEST-" + PACKAGE + name + ".xml")
        suite = ET.parse(path).getroot()
        if suite.tag != "testsuite" or suite.get("name") != PACKAGE + name:
            raise ValueError("Unexpected JUnit suite: " + name)
        cases = suite.findall("testcase")
        identities = Counter(case.get("name") for case in cases)
        if int(suite.get("tests", "-1")) != len(cases):
            raise ValueError("JUnit count disagrees with actual cases: " + name)
        if any(identities[case] != 1 for case in required):
            raise ValueError("Missing or duplicated required cases: " + name)
        if any(count != 1 for count in identities.values()):
            raise ValueError("Duplicate JUnit cases: " + name)
        if any(int(suite.get(kind, "-1")) != 0 for kind in ("failures", "errors", "skipped")):
            raise ValueError("JUnit reports unsuccessful cases: " + name)
        if any(case.find(kind) is not None for case in cases for kind in ("failure", "error", "skipped")):
            raise ValueError("JUnit contains unsuccessful cases: " + name)
        result[name] = {"required_passed": len(required), "total_passed": len(cases)}
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    print(json.dumps(verify(args.directory), indent=2))
