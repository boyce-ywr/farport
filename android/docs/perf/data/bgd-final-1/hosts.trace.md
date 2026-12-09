trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      45.8     0.57     1.23
AndroidOwner:measureAndLayout                           126      22.4     0.18     0.34
animation                                                74      17.0     0.23     0.37
traversal                                                81      15.9     0.20     0.64
draw-VRI[MainActivity]                                   81      15.3     0.19     0.63
input                                                    81      12.4     0.15     0.27
VRI[MainActivity]                                        81      12.2     0.15     0.27
compose:lazy:prefetch:compose                            46      11.7     0.25     0.43
Record View#draw()                                       81      11.0     0.14     0.56
compose:lazy:prefetch:measure                            46      10.4     0.23     0.34
AndroidOwner:draw                                        81       9.9     0.12     0.55
compose:lazy:prefetch:execute:urgent                     17       9.8     0.58     0.74
Compose:recompose                                        46       9.5     0.21     0.36
TextStringSimpleNode::measure                           107       9.1     0.08     0.23
AndroidOwner:onTouch                                     96       6.7     0.07     0.27
compose:lazy:prefetch:apply                              46       3.8     0.08     0.14
TextLayout:initLayout                                   104       3.8     0.04     0.08
postAndWait                                              81       3.8     0.05     0.07
PausedComposition:applyChanges                           46       3.6     0.08     0.13
Constructing StaticLayout                               104       3.2     0.03     0.07
AndroidOwner:outOfFrameExecutor                          44       2.6     0.06     0.15
Compose:deactivate                                       46       2.4     0.05     0.15
Compose:onForgotten                                      65       1.0     0.02     0.12
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.06
Compose:recordChanges                                    46       0.8     0.02     0.04
Compose:onPositionedCallbacks                            80       0.4     0.01     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xea7f0      1       0.4     0.41     0.41
ViewPostImeInputStage id=0xea7f0e3f                       1       0.4     0.35     0.35
Choreographer#onVsync                                    81       0.4     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xe#         2       0.2     0.12     0.14
Compose:onRemembered                                     46       0.2     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xc#c        2       0.2     0.11     0.15
deliverInputEvent src=0x# eventTimeNano=# id=0xe44c#      1       0.2     0.20     0.20
ViewPostImeInputStage id=0xe#                             2       0.2     0.10     0.12
deliverInputEvent src=0x# eventTimeNano=# id=0xda#bb      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xcbdec      1       0.2     0.19     0.19
ViewPostImeInputStage id=0xe44c#                          1       0.2     0.19     0.19
ViewPostImeInputStage id=0xc#c                            2       0.2     0.09     0.12
deliverInputEvent src=0x# eventTimeNano=# id=0xf8d5f      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xd2ca9      1       0.2     0.19     0.19

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     464.6     5.74     6.69
Drawing  0.00  0.00 #.00 #.00                            81     457.9     5.65     6.59
eglSwapBuffersWithDamageKHR                              81     424.7     5.24     6.06
egl::Surface::swapWithDamage                             81     424.1     5.24     6.05
WindowSurfaceVk::swapImpl                                81     423.9     5.23     6.05
WindowSurfaceVk::present                                 81     423.7     5.23     6.04
QueuePresentKHR                                          81     418.9     5.17     5.98
flush commands                                           81      20.5     0.25     0.35
~GraphicBuffer                                           81      14.5     0.18     0.28
freeBuffer                                               81      14.5     0.18     0.28
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.3     0.07     0.15
queueBuffer                                             162      10.1     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.1     0.03     0.09
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.9     0.05     0.13
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       3.8     0.02     0.08
Renderer::flushRenderPassCommands                       162       3.5     0.02     0.06
FillRectOp                                              788       3.4     0.00     0.04
RenderPassCommandBufferHelper::flushToPrimary           162       3.4     0.02     0.06
SecondaryCommandBuffer::executeCommands                 245       2.9     0.01     0.05
AtlasTextOp                                             494       2.7     0.01     0.03
CircularRRectOp                                        1052       2.7     0.00     0.06
PathStencilCoverOp                                      162       2.5     0.02     0.05
syncFrameState                                           81       2.3     0.03     0.05
prepareTree                                              81       2.0     0.03     0.05
Renderer::flushOutsideRPCommands                         83       1.4     0.02     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.02
importBuffer                                             81       1.2     0.02     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.02
query                                                  1863       1.0     0.00     0.01
Acquire Swap Image Before Swap                           81       1.0     0.01     0.09
AcquireNextImageKHR                                      81       1.0     0.01     0.09
CommandQueue::submitCommands                            162       0.8     0.01     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.7     0.01     0.08
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
CircleOp                                                174       0.7     0.00     0.02
DrawAtlasPathOp                                         162       0.6     0.00     0.01
egl::Surface::prepareSwap                               162       0.6     0.00     0.02
CommandQueue::queueSubmit                               162       0.6     0.00     0.02
CALLBACK_ANIMATION                                       71       0.5     0.01     0.01
dumpingMemoryStatistics                                  81       0.4     0.01     0.02
