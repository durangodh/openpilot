# S20 FE holder: the tray (OpenSCAD "shell") - the EON piece's foot pocket + post/tongue/fin ("add") - its screw pilots
import trimesh, numpy as np
ld = trimesh.load
shell, add, pil, e0 = ld('shell.stl'), ld('add.stl'), ld('cuts.stl'), ld('eon.stl')
nn = np.array([0.93, 0, -0.37]); nn /= np.linalg.norm(nn)                # the magnet face's normal
dep = (e0.vertices @ nn).max() - e0.vertices @ nn
fp = e0.vertices[dep > 12]                                               # the foot: deeper than 12 mm under the face
grow = np.array([[dx, dy, dz] for dx in (-.4, .4) for dy in (-.4, .4) for dz in (-.4, .4)])
foot = trimesh.convex.convex_hull((fp[:, None, :] + grow[None]).reshape(-1, 3))
post_face = 2.5 + 10.0 - 6.4
pocket = trimesh.boolean.intersection([foot, trimesh.creation.box(bounds=[[-90, -90, -60], [90, 90, post_face + 0.04]])], engine='manifold')
body = trimesh.boolean.difference([shell, pocket], engine='manifold')
body = trimesh.boolean.union([body, add], engine='manifold')
body = trimesh.boolean.difference([body, pil], engine='manifold')
body = sorted(body.split(only_watertight=False), key=lambda q: -abs(q.volume))[0]
