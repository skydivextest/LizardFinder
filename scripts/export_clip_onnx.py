import os
import shutil
import torch
from transformers import CLIPModel, CLIPTokenizer

MODEL_ID = "openai/clip-vit-base-patch32"
OUT_DIR = "app/src/main/assets"


class VisionWrapper(torch.nn.Module):
    def __init__(self, model: CLIPModel):
        super().__init__()
        self.model = model

    def forward(self, pixel_values):
        return self.model.get_image_features(pixel_values=pixel_values)


class TextWrapper(torch.nn.Module):
    def __init__(self, model: CLIPModel):
        super().__init__()
        self.model = model

    def forward(self, input_ids):
        return self.model.get_text_features(input_ids=input_ids)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    print(f"Downloading {MODEL_ID}...")
    model = CLIPModel.from_pretrained(MODEL_ID)
    model.eval()

    tokenizer = CLIPTokenizer.from_pretrained(MODEL_ID)
    saved_tok_dir = "_tmp_tok"
    tokenizer.save_pretrained(saved_tok_dir)
    shutil.copy(os.path.join(saved_tok_dir, "vocab.json"), os.path.join(OUT_DIR, "vocab.json"))
    shutil.copy(os.path.join(saved_tok_dir, "merges.txt"), os.path.join(OUT_DIR, "merges.txt"))
    shutil.rmtree(saved_tok_dir)

    print("Exporting vision_encoder.onnx...")
    dummy_img = torch.randn(1, 3, 224, 224, dtype=torch.float32)
    torch.onnx.export(
        VisionWrapper(model),
        dummy_img,
        os.path.join(OUT_DIR, "vision_encoder.onnx"),
        input_names=["pixel_values"],
        output_names=["image_features"],
        opset_version=17,
    )

    print("Exporting text_encoder.onnx...")
    dummy_ids = torch.zeros((1, 77), dtype=torch.long)
    torch.onnx.export(
        TextWrapper(model),
        dummy_ids,
        os.path.join(OUT_DIR, "text_encoder.onnx"),
        input_names=["input_ids"],
        output_names=["text_features"],
        opset_version=17,
    )
    print("Done! Assets written to", OUT_DIR)


if __name__ == "__main__":
    main()
