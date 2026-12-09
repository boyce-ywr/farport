trace window: 5376 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      44.6     0.55     1.10
AndroidOwner:measureAndLayout                           173      22.1     0.13     0.32
compose:lazy:prefetch:execute:urgent                     42      19.4     0.46     0.71
traversal                                                81      17.3     0.21     0.66
draw-VRI[MainActivity]                                   81      16.7     0.21     0.65
animation                                                74      15.5     0.21     0.40
Record View#draw()                                       81      12.1     0.15     0.59
compose:lazy:prefetch:measure                            57      11.4     0.20     0.32
input                                                    81      11.3     0.14     0.23
VRI[MainActivity]                                        81      11.2     0.14     0.23
AndroidOwner:draw                                        81      10.7     0.13     0.58
TextStringSimpleNode::measure                           112      10.5     0.09     0.24
compose:lazy:prefetch:compose                            57      10.1     0.18     0.29
Compose:recompose                                        96       8.1     0.08     0.23
AndroidOwner:onTouch                                     96       6.1     0.06     0.24
postAndWait                                              81       4.0     0.05     0.08
TextLayout:initLayout                                   112       3.9     0.03     0.08
compose:lazy:prefetch:apply                              57       3.8     0.07     0.09
PausedComposition:applyChanges                           57       3.6     0.06     0.08
Constructing StaticLayout                               112       3.3     0.03     0.07
AndroidOwner:outOfFrameExecutor                          55       3.1     0.06     0.09
Compose:deactivate                                       58       2.9     0.05     0.09
Compose:onForgotten                                      58       1.2     0.02     0.06
Choreographer#scheduleVsyncLocked                        82       0.9     0.01     0.02
Compose:recordChanges                                    57       0.6     0.01     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xc#c55      1       0.3     0.35     0.35
Choreographer#onVsync                                    81       0.3     0.00     0.01
ViewPostImeInputStage id=0xc#c55                          1       0.3     0.30     0.30
Compose:onPositionedCallbacks                            84       0.3     0.00     0.01
Recomposer:recompose                                      3       0.3     0.09     0.11
Compose:onRemembered                                     57       0.2     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xd4e#b      1       0.2     0.22     0.22
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         2       0.2     0.10     0.10
deliverInputEvent src=0x# eventTimeNano=# id=0xd#         2       0.2     0.10     0.11
deliverInputEvent src=0x# eventTimeNano=# id=0xf1e8e      1       0.2     0.19     0.19
ViewPostImeInputStage id=0xd4e#bd                         1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xfe18b      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xc3ed#      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xfb7a#      1       0.2     0.18     0.18
deliverInputEvent src=0x# eventTimeNano=# id=0xd#d#       1       0.2     0.18     0.18

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     564.0     6.96     8.17
Drawing  0.00  0.00 #.00 #.00                            81     556.9     6.88     7.96
eglSwapBuffersWithDamageKHR                              81     519.6     6.41     7.38
egl::Surface::swapWithDamage                             81     519.1     6.41     7.37
WindowSurfaceVk::swapImpl                                81     518.8     6.40     7.37
WindowSurfaceVk::present                                 81     518.6     6.40     7.36
QueuePresentKHR                                          81     513.2     6.34     7.30
flush commands                                           81      21.2     0.26     0.37
~GraphicBuffer                                           81      15.5     0.19     0.37
freeBuffer                                               81      15.4     0.19     0.37
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.8     0.07     0.13
queueBuffer                                             162       9.0     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.7     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.4     0.03     0.08
Renderer::flushRenderPassCommands                       162       4.0     0.02     0.06
RenderPassCommandBufferHelper::flushToPrimary           162       3.8     0.02     0.06
FillRectOp                                              714       3.7     0.01     0.04
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.3     0.04     0.06
SecondaryCommandBuffer::executeCommands                 244       3.3     0.01     0.06
AtlasTextOp                                             560       3.2     0.01     0.05
PathStencilCoverOp                                      162       2.6     0.02     0.05
syncFrameState                                           81       2.6     0.03     0.06
prepareTree                                              81       2.3     0.03     0.05
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     51       1.8     0.04     0.05
CircularRRectOp                                         648       1.5     0.00     0.01
Renderer::flushOutsideRPCommands                         82       1.5     0.02     0.03
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.01     0.02
importBuffer                                             81       1.2     0.01     0.03
DrawAtlasPathOp                                         532       1.1     0.00     0.01
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
query                                                  1863       1.0     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.00     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.7     0.01     0.03
egl::Surface::prepareSwap                               162       0.6     0.00     0.02
CircleOp                                                172       0.6     0.00     0.01
FillRRectOp                                             162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.5     0.00     0.01
