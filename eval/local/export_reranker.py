"""把 onnx-community Qwen3-Reranker q4 改成只输出最后位置的 [no, yes] 两个 logits。

原图输出全词表 logits [batch, seq, 151669]（单条约 90 MB）和 56 个 present.* KV 张量；
手机只需要最后一个位置上 no / yes 两个值。做法：
1. 在 lm_head（MatMulNBits）前对 norm 输出切片，只保留最后一个位置；
2. lm_head 之后 Gather [no=2152, yes=9693]，Squeeze 成 [batch, 2]，输出名 yes_no_logits；
3. 删除全词表 logits 输出；保留 present.* KV 输出：App 先算一次共同开头（系统提示 + 指令 + 问题）
   取 KV，再对每条记忆只算自己的 token，省掉每条重复计算约 80 个 token；
4. MatMulNBits 的 accuracy_level 由 4 改为 1：4 允许把激活压成 int8 计算，ARM 与 x86 的近似误差不同
   （Y700 上同一对文本 0.62 vs 服务器 0.78），1 全程 fp32，两端一致（服务器 0.81）。
官方打分 = softmax([no, yes])[1]，与 worker.py 相同。左填充时最后一列总是真实 token。
"""
import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

HERE = Path(__file__).resolve().parent
SRC = HERE / 'models/reranker/onnx/model_q4.onnx'
DST = HERE / 'models/reranker/onnx/model_q4_yesno.onnx'
NO, YES = 2152, 9693


def main():
    model = onnx.load(SRC)
    graph = model.graph
    lm_head = next(n for n in graph.node if 'logits' in n.output)
    assert lm_head.op_type == 'MatMulNBits', lm_head.op_type
    hidden = lm_head.input[0]

    graph.initializer.extend([
        numpy_helper.from_array(np.array([-1], dtype=np.int64), 'yesno_slice_start'),
        numpy_helper.from_array(np.array([np.iinfo(np.int64).max], dtype=np.int64), 'yesno_slice_end'),
        numpy_helper.from_array(np.array([1], dtype=np.int64), 'yesno_axis1'),
        numpy_helper.from_array(np.array([NO, YES], dtype=np.int64), 'yesno_ids'),
    ])
    last = helper.make_node('Slice', [hidden, 'yesno_slice_start', 'yesno_slice_end', 'yesno_axis1'],
                            ['yesno_last_hidden'], name='yesno_slice_last')
    lm_head.input[0] = 'yesno_last_hidden'
    lm_head.output[0] = 'yesno_last_logits'          # [batch, 1, vocab]
    pick = helper.make_node('Gather', ['yesno_last_logits', 'yesno_ids'], ['yesno_pair'], axis=2, name='yesno_gather')
    squeeze = helper.make_node('Squeeze', ['yesno_pair', 'yesno_axis1'], ['yes_no_logits'], name='yesno_squeeze')
    index = list(graph.node).index(lm_head)
    graph.node.insert(index, last)
    graph.node.extend([pick, squeeze])

    for node in graph.node:
        if node.op_type == 'MatMulNBits':
            for attr in node.attribute:
                if attr.name == 'accuracy_level':
                    attr.i = 1

    keep = [o for o in graph.output if o.name != 'logits']
    del graph.output[:]
    graph.output.extend(keep)
    graph.output.append(helper.make_tensor_value_info('yes_no_logits', TensorProto.FLOAT, ['batch_size', 2]))
    onnx.checker.check_model(model, full_check=False)
    onnx.save(model, DST)
    print('saved', DST, DST.stat().st_size)


if __name__ == '__main__':
    sys.exit(main())
