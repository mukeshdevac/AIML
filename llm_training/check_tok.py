from sentencepiece import sentencepiece_model_pb2 as sp_pb2
import sentencepiece as spm
from transformers import AutoTokenizer

def bytes_to_unicode():
    bs = list(range(ord("!"), ord("~") + 1)) + list(range(ord("¡"), ord("¬") + 1)) + list(range(ord("®"), ord("ÿ") + 1))
    cs = bs[:]
    n = 0
    for b in range(256):
        if b not in bs:
            bs.append(b)
            cs.append(256 + n)
            n += 1
    return dict(zip(bs, [chr(c) for c in cs]))

b2u = bytes_to_unicode()
def encode_b2u(text: str) -> str:
    # Keep <|...|> intact, map other UTF-8 bytes
    import re
    parts = re.split(r"(<\|[^|]+\|>)", text)
    out = []
    for p in parts:
        if p.startswith("<|") and p.endswith("|>"):
            out.append(p)
        else:
            out.append("".join(b2u[b] for b in p.encode("utf-8")))
    return "".join(out)

m = sp_pb2.ModelProto()
m.ParseFromString(open("tflite_eon/spm.model", "rb").read())
for i in range(1, 17):
    if m.pieces[i].piece.startswith("<"):
        m.pieces[i].type = sp_pb2.ModelProto.SentencePiece.USER_DEFINED
open("tflite_eon/spm_test.model", "wb").write(m.SerializeToString())

sp = spm.SentencePieceProcessor()
sp.Load("tflite_eon/spm_test.model")
tk = AutoTokenizer.from_pretrained("out_eon_smollm2")
s = '<|im_start|>user\nGoal: hi<|im_end|>\n<|im_start|>assistant\n{"action":"'
print("SP_b2u:", sp.EncodeAsIds(encode_b2u(s)))
print("HF    :", tk.encode(s))
