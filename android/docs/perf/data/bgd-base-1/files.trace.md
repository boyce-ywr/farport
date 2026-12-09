trace window: 5385 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      48.7     0.60     1.50
AndroidOwner:measureAndLayout                           173      23.7     0.14     0.35
traversal                                                81      17.8     0.22     0.75
compose:lazy:prefetch:execute:urgent                     38      17.7     0.47     0.70
draw-VRI[MainActivity]                                   81      17.2     0.21     0.73
animation                                                74      16.9     0.23     0.42
input                                                    81      13.5     0.17     0.33
VRI[MainActivity]                                        81      13.3     0.16     0.32
Record View#draw()                                       81      12.5     0.15     0.65
compose:lazy:prefetch:measure                            57      11.9     0.21     0.36
AndroidOwner:draw                                        80      11.1     0.14     0.63
TextStringSimpleNode::measure                           112      11.0     0.10     0.25
compose:lazy:prefetch:compose                            57      10.3     0.18     0.31
Compose:recompose                                        96       8.3     0.09     0.24
AndroidOwner:onTouch                                     96       7.5     0.08     0.21
postAndWait                                              81       4.2     0.05     0.07
TextLayout:initLayout                                   112       4.2     0.04     0.10
compose:lazy:prefetch:apply                              57       3.9     0.07     0.10
PausedComposition:applyChanges                           57       3.7     0.06     0.09
Constructing StaticLayout                               112       3.6     0.03     0.09
AndroidOwner:outOfFrameExecutor                          55       3.1     0.06     0.10
Compose:deactivate                                       58       2.8     0.05     0.10
Compose:onForgotten                                      58       1.2     0.02     0.06
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.03
Compose:recordChanges                                    57       0.6     0.01     0.03
Choreographer#onVsync                                    81       0.4     0.00     0.01
Compose:onPositionedCallbacks                            84       0.3     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xe5bdb      1       0.3     0.30     0.30
deliverInputEvent src=0x# eventTimeNano=# id=0xf6ae6      1       0.3     0.27     0.27
deliverInputEvent src=0x# eventTimeNano=# id=0xc5f29      1       0.3     0.27     0.27
ViewPostImeInputStage id=0xe5bdbbd9                       1       0.3     0.25     0.25
ViewPostImeInputStage id=0xf6ae6d3a                       1       0.2     0.25     0.25
Recomposer:recompose                                      3       0.2     0.08     0.09
Compose:onRemembered                                     57       0.2     0.00     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xda2c4      1       0.2     0.23     0.23
ViewPostImeInputStage id=0xc5f29af1                       1       0.2     0.23     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xc7aab      1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xc6bc0      1       0.2     0.20     0.20
ViewPostImeInputStage id=0xda2c4d17                       1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xe5f71      1       0.2     0.20     0.20

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     578.0     7.14     9.08
Drawing  0.00  0.00 #.00 #.00                            81     570.8     7.05     8.95
eglSwapBuffersWithDamageKHR                              81     532.4     6.57     8.21
egl::Surface::swapWithDamage                             81     531.9     6.57     8.21
WindowSurfaceVk::swapImpl                                81     531.6     6.56     8.20
WindowSurfaceVk::present                                 81     531.5     6.56     8.20
QueuePresentKHR                                          81     526.2     6.50     8.12
flush commands                                           81      21.8     0.27     0.44
~GraphicBuffer                                           81      15.9     0.20     0.47
freeBuffer                                               81      15.8     0.19     0.46
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.0     0.07     0.20
queueBuffer                                             162       9.1     0.06     0.15
ContextVk::flushAndSubmitCommands                       162       5.6     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.6     0.03     0.08
Renderer::flushRenderPassCommands                       162       3.9     0.02     0.07
FillRectOp                                              706       3.8     0.01     0.07
RenderPassCommandBufferHelper::flushToPrimary           162       3.7     0.02     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.4     0.04     0.06
AtlasTextOp                                             552       3.3     0.01     0.05
SecondaryCommandBuffer::executeCommands                 244       3.3     0.01     0.07
PathStencilCoverOp                                      162       2.7     0.02     0.05
syncFrameState                                           81       2.7     0.03     0.06
prepareTree                                              81       2.4     0.03     0.05
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     51       1.9     0.04     0.05
Renderer::flushOutsideRPCommands                         82       1.6     0.02     0.05
CircularRRectOp                                         638       1.6     0.00     0.02
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
importBuffer                                             81       1.2     0.01     0.02
DrawAtlasPathOp                                         534       1.1     0.00     0.02
Acquire Swap Image Before Swap                           81       1.1     0.01     0.09
query                                                  1863       1.0     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.09
CommandQueue::submitCommands                            162       0.8     0.01     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.8     0.01     0.07
egl::Surface::prepareSwap                               162       0.6     0.00     0.02
CircleOp                                                172       0.6     0.00     0.02
FillRRectOp                                             162       0.6     0.00     0.03
CommandQueue::queueSubmit                               162       0.5     0.00     0.01
