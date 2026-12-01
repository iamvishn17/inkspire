# DeepSeek rebuild foundation

This branch integrates the supplied DeepSeek Kotlin workspace source as the new MainActivity and sets version 0.5.0-deepseek (versionCode 8).

This is a UI/architecture foundation, not a complete drawing app. The supplied source explicitly wires fake controllers through fakeEngineBundle(), and CanvasHost displays 'Drawing engine not attached · gesture scaffold active'. File open/save/import/export callbacks are not connected. Selection, filters and several tools remain WIP.

Next: connect verified real drawing engine, tiled renderer and stylus input; connect document persistence and import/export; then test phone and tablet layouts.