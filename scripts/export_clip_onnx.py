import os
import shutil
import urllib.request
import torch
from transformers import CLIPModel, CLIPTokenizer

MODEL_ID = "openai/clip-vit-base-patch32"
OUT_DIR = "app/src/main/assets"
HF_BASE = "https://huggingface.co/openai/clip-vit-base-patch32/resolve/main"


class VisionWrapper(torch.nn.Module):
    def __init__(self, model: CLIPModel):
        super().__init__()
        self.vision_model = model.vision_model
        self.visual_projection = model.visual_projection

    def forward(self, pixel_values):
        out = self.vision_model(pixel_values=pixel_values)
        return self.visual_projection(out.pooler_output)


class TextWrapper(torch.nn.Module):
    def __init__(self, model: CLIPModel):
        super().__init__()
        self.text_model = model.text_model
        self.text_projection = model.text_projection

    def forward(self, input_ids):
        out = self.text_model(input_ids=input_ids)
        return self.text_projection(out.pooler_output)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    print(f"Downloading {MODEL_ID}...")
    model = CLIPModel.from_pretrained(MODEL_ID)
    model.eval()

    tokenizer = CLIPTokenizer.from_pretrained(MODEL_ID)
    saved_tok_dir = "_tmp_tok"
    tokenizer.save_pretrained(saved_tok_dir)
    try:
        for filename in ("vocab.json", "merges.txt"):
            source = os.path.join(saved_tok_dir, filename)
            if os.path.isfile(source):
                shutil.copy2(source, os.path.join(OUT_DIR, filename))
            else:
                raise FileNotFoundError(source)
    except FileNotFoundError:
        for filename in ("vocab.json", "merges.txt"):
            url = f"{HF_BASE}/{filename}"
            urllib.request.urlretrieve(url, os.path.join(OUT_DIR, filename))
    finally:
        shutil.rmtree(saved_tok_dir, ignore_errors=True)

    vision_wrapper = VisionWrapper(model)
    text_wrapper = TextWrapper(model)

    dummy_img = torch.randn(1, 3, 224, 224, dtype=torch.float32)
    dummy_ids = torch.zeros((1, 77), dtype=torch.long)

    with torch.no_grad():
        v_out = vision_wrapper(dummy_img)
        t_out = text_wrapper(dummy_ids)
    print(f"Verified vision output shape: {tuple(v_out.shape)}")
    print(f"Verified text output shape:   {tuple(t_out.shape)}")
    assert v_out.shape == (1, 512), f"Expected vision (1, 512), got {tuple(v_out.shape)}"
    assert t_out.shape == (1, 512), f"Expected text (1, 512), got {tuple(t_out.shape)}"

    print("Exporting vision_encoder.onnx...")
    torch.onnx.export(
        vision_wrapper,
        dummy_img,
        os.path.join(OUT_DIR, "vision_encoder.onnx"),
        input_names=["pixel_values"],
        output_names=["image_features"],
        opset_version=17,
        dynamo=False,
    )

    print("Exporting text_encoder.onnx...")
    torch.onnx.export(
        text_wrapper,
        dummy_ids,
        os.path.join(OUT_DIR, "text_encoder.onnx"),
        input_names=["input_ids"],
        output_names=["text_features"],
        opset_version=17,
        dynamo=False,
    )
    print("Done! Assets written to", OUT_DIR)


if __name__ == "__main__":
    main()