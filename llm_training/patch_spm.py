from pathlib import Path
from sentencepiece import sentencepiece_model_pb2 as sp_pb2

p = Path(__file__).resolve().parent / "tflite_eon" / "spm.model"
m = sp_pb2.ModelProto()
m.ParseFromString(p.read_bytes())
m.trainer_spec.unk_id = 0
m.pieces[0].type = sp_pb2.ModelProto.SentencePiece.UNKNOWN
patched_special = 0
for i in range(1, min(32, len(m.pieces))):
    if m.pieces[i].piece.startswith("<") and m.pieces[i].piece.endswith(">"):
        m.pieces[i].type = sp_pb2.ModelProto.SentencePiece.USER_DEFINED
        patched_special += 1
p.write_bytes(m.SerializeToString())
print(f"Patched unk_id=0 and {patched_special} USER_DEFINED special tokens in {p}")
