package com.gudu.xsd.modules.dish.knowledge;

/** 北京区隔离选证的固定版本，费率按纳元/词元。不能由问题或外部参数指定。 */
enum QwenGeneration {
    FLASH_37("qwen3.7-flash",200,800,10_000_000L),
    FLASH_38("qwen3.8-flash",800,2700,30_195_200L);

    final String model;
    final long input, output, batchCap;

    QwenGeneration(String model,long input,long output,long batchCap) {
        this.model=model;
        this.input=input;
        this.output=output;
        this.batchCap=batchCap;
    }

    long hold() { return 1024L*input+96L*output; }
    String space() { return "cn-beijing/"+model; }
}
