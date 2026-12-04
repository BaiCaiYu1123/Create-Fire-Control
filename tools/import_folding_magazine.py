"""Convert the four folding-magazine Blockbench projects into shared mesh data."""

import argparse
import base64
import json
import math
from pathlib import Path


VARIANTS = {"": "single", " 前": "front", " 中": "middle", " 后": "back"}
FACE_CORNERS = {
    "north": (2, 3, 0, 1), "east": (6, 2, 1, 5), "south": (7, 6, 5, 4),
    "west": (3, 7, 4, 0), "up": (3, 2, 6, 7), "down": (4, 5, 1, 0),
}


def rotate(point, angles):
    # Blockbench's Free model elements use THREE's ZYX Euler order.
    point = list(point)
    for axis, angle in enumerate(angles):
        a, b = (axis + 1) % 3, (axis + 2) % 3
        c, s = math.cos(math.radians(angle)), math.sin(math.radians(angle))
        point[a], point[b] = c * point[a] - s * point[b], s * point[a] + c * point[b]
    return point


def export_part(element, group):
    origin = element["origin"]
    rotation = element.get("rotation", [0, 0, 0])

    def vertex(point, uv):
        position = rotate(point, rotation)
        return [round(p + o, 8) for p, o in zip(position, origin)] + uv

    faces = []
    if element["type"] == "mesh":
        for face in element["faces"].values():
            if face["texture"] is not None:
                faces.append([vertex(element["vertices"][key], face["uv"][key]) for key in face["vertices"]])
    else:
        x, y, z = zip(element["from"], element["to"])
        corners = [(x[a], y[b], z[c]) for c in range(2) for a, b in ((0, 0), (1, 0), (1, 1), (0, 1))]
        for direction, face in element["faces"].items():
            if face["texture"] is None:
                continue
            u1, v1, u2, v2 = face["uv"]
            uv = [[u1, v1], [u2, v1], [u2, v2], [u1, v2]]
            turn = face.get("rotation", 0) // 90
            uv = uv[-turn:] + uv[:-turn]
            faces.append([vertex([p - o for p, o in zip(corners[key], origin)], coords)
                          for key, coords in zip(FACE_CORNERS[direction], uv)])

    # The source includes a zero-width cube. Its coincident faces would z-fight.
    if any(max(v[axis] for face in faces for v in face) == min(v[axis] for face in faces for v in face)
           for axis in range(3)):
        return None
    return [group, faces]


def convert(project):
    groups = {group["uuid"]: group for group in project["groups"]}
    elements = {element["uuid"]: element for element in project["elements"]}
    animation, = project["animations"]
    group_names = {"bone": 1, "外": 1, "内": 2}
    parts = []

    def visit(nodes, group=0):
        for node in nodes:
            if isinstance(node, dict):
                visit(node["children"], group_names[groups[node["uuid"]]["name"]])
            elif elements[node]["export"] and elements[node].get("visibility", True):
                part = export_part(elements[node], group)
                if part:
                    parts.append(part)

    visit(project["outliner"])

    def hinge(name):
        group, = [group for group in groups.values() if group["name"] == name]
        frames = animation["animators"][group["uuid"]]["keyframes"]
        end, = [frame for frame in frames if frame["channel"] == "rotation" and frame["time"] == animation["length"]]
        return [group["origin"], float(end["data_points"][0]["z"])]

    return [round(animation["length"] * 20), hinge("bone"), hinge("内")], parts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_directory", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1] / "src/main/resources/assets/create_fire_control"
    destination = root / "folding_magazine"
    destination.mkdir(exist_ok=True)
    texture_path = root / "textures/block/folding_magazine.png"
    motion, texture = None, None
    for suffix, variant in VARIANTS.items():
        project = json.loads((args.model_directory / f"折叠弹仓{suffix}.bbmodel").read_text(encoding="utf-8"))
        current_motion, parts = convert(project)
        current_texture = base64.b64decode(project["textures"][0]["source"].split(",", 1)[1])
        if motion is not None and (motion != current_motion or texture != current_texture):
            raise ValueError("All four parts must use the same animation and texture")
        motion, texture = current_motion, current_texture
        (destination / f"{variant}.json").write_text(
            "[\n" + json.dumps(motion, separators=(",", ":")) + ",\n[\n"
            + ",\n".join(json.dumps(part, separators=(",", ":")) for part in parts) + "\n]\n]\n", encoding="utf-8")
    texture_path.write_bytes(texture)


if __name__ == "__main__":
    main()
