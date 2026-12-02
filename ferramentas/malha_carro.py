"""Gera o mapa de estradas da tela do carro (Android Auto): android/app/src/main/assets/malha.bin

Junta, num arquivo binário pequeno e rápido de abrir no celular:
  - dados/estradas.json   (malha da região: rodovias, vicinais e estradas de terra, OpenStreetMap)
  - dados/rodovias/*.json (BR e estaduais com nome e trecho sem asfalto, OpenStreetMap)

Rodar de novo sempre que dados/estradas.json ou dados/rodovias mudarem:
    python3 ferramentas/malha_carro.py

Formato (little endian):
  "MLH2"
  int x0, int y0, int nNos, nNos x (int dx, int dy)      -> lon = (dx+x0)/1e5, lat = (dy+y0)/1e5
  int nArestas, nArestas x (int a, int b, byte classe, short nForma, nForma x (int dx, int dy))
      classe 0..2 asfalto, 3/4/6 vicinal, 5/7 terra; forma = pontos do meio da estrada, de a para b
  int nRod, nRod x (byte tipo 'F'/'E', byte semAsfalto, short len, utf8 nome, int nPts, nPts x (float lon, float lat))
"""
import glob
import json
import os
import struct

RAIZ = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SAIDA = os.path.join(RAIZ, "android", "app", "src", "main", "assets", "malha.bin")


def main():
    e = json.load(open(os.path.join(RAIZ, "dados", "estradas.json"), encoding="utf8"))
    b = bytearray(b"MLH2")
    n = e["n"]
    b += struct.pack("<iii", e["x0"], e["y0"], len(n) // 2)
    b += struct.pack("<%di" % len(n), *n)
    ar = e["e"]
    b += struct.pack("<i", len(ar))
    for a in ar:
        forma = a[4:]  # pontos do meio da estrada (mesma codificação dos nós), na ordem de a para b
        b += struct.pack("<iibh", a[0], a[1], a[3], len(forma) // 2)
        if forma:
            b += struct.pack("<%di" % len(forma), *forma)
    rods, vistos = [], set()
    for f in sorted(glob.glob(os.path.join(RAIZ, "dados", "rodovias", "*.json"))):
        for r in json.load(open(f, encoding="utf8"))["rod"]:
            chave = (r[1], tuple(map(tuple, r[3][:2])), len(r[3]))
            if chave in vistos or len(r[3]) < 2:
                continue  # o mesmo pedaço aparece nos dois estados da divisa
            vistos.add(chave)
            rods.append(r)
    b += struct.pack("<i", len(rods))
    for tipo, nome, sem, pts in rods:
        nb = nome.encode("utf8")
        b += struct.pack("<bbh", ord(tipo[0]), 1 if sem else 0, len(nb)) + nb
        b += struct.pack("<i", len(pts))
        b += struct.pack("<%df" % (2 * len(pts)), *[c for p in pts for c in p])
    os.makedirs(os.path.dirname(SAIDA), exist_ok=True)
    open(SAIDA, "wb").write(b)
    print(f"{SAIDA}: {len(b)/1e6:.1f} MB · {len(n)//2} nós · {len(ar)} estradas · {len(rods)} rodovias")


if __name__ == "__main__":
    main()
