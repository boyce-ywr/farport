trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      45.6     0.56     1.13
AndroidOwner:measureAndLayout                           173      22.0     0.13     0.33
compose:lazy:prefetch:execute:urgent                     40      17.9     0.45     0.75
traversal                                                81      16.2     0.20     0.66
animation                                                76      15.7     0.21     0.38
draw-VRI[MainActivity]                                   81      15.6     0.19     0.66
input                                                    81      13.2     0.16     0.24
VRI[MainActivity]                                        81      13.0     0.16     0.24
compose:lazy:prefetch:measure                            57      11.0     0.19     0.34
Record View#draw()                                       81      10.9     0.13     0.60
TextStringSimpleNode::measure                           112      10.1     0.09     0.23
compose:lazy:prefetch:compose                            57       9.8     0.17     0.30
AndroidOwner:draw                                        81       9.5     0.12     0.58
Compose:recompose                                        97       7.9     0.08     0.25
AndroidOwner:onTouch                                     96       7.7     0.08     0.24
postAndWait                                              81       4.1     0.05     0.08
TextLayout:initLayout                                   112       3.8     0.03     0.08
compose:lazy:prefetch:apply                              57       3.8     0.07     0.09
PausedComposition:applyChanges                           57       3.6     0.06     0.09
Constructing StaticLayout                               112       3.2     0.03     0.07
AndroidOwner:outOfFrameExecutor                          54       3.0     0.06     0.11
Compose:deactivate                                       58       2.7     0.05     0.11
Choreographer#scheduleVsyncLocked                        82       1.3     0.02     0.05
Compose:onForgotten                                      58       1.1     0.02     0.07
Compose:recordChanges                                    57       0.6     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xce#ad      1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xe#         3       0.3     0.11     0.14
Choreographer#onVsync                                    81       0.3     0.00     0.01
Compose:onPositionedCallbacks                            85       0.3     0.00     0.02
ViewPostImeInputStage id=0xce#ade                         1       0.3     0.29     0.29
ViewPostImeInputStage id=0xe#                             3       0.3     0.10     0.13
Recomposer:recompose                                      3       0.3     0.09     0.10
Compose:onRemembered                                     57       0.3     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xd9e#       1       0.2     0.21     0.21
deliverInputEvent src=0x# eventTimeNano=# id=0xfde8a      1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xff#f8      1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xd33eb      1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xc#bd3      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xe4d7a      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xfe1ab      1       0.2     0.19     0.19

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     559.4     6.91     8.58
Drawing  0.00  0.00 #.00 #.00                            81     552.2     6.82     8.46
eglSwapBuffersWithDamageKHR                              81     513.4     6.34     7.79
egl::Surface::swapWithDamage                             81     512.9     6.33     7.78
WindowSurfaceVk::swapImpl                                81     512.6     6.33     7.78
WindowSurfaceVk::present                                 81     512.4     6.33     7.77
QueuePresentKHR                                          81     507.5     6.27     7.71
flush commands                                           81      22.3     0.28     0.39
~GraphicBuffer                                           81      15.3     0.19     0.35
freeBuffer                                               81      15.2     0.19     0.35
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.5     0.08     0.16
queueBuffer                                             162       9.2     0.06     0.17
ContextVk::flushAndSubmitCommands                       162       5.2     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.6     0.03     0.09
FillRectOp                                              712       3.8     0.01     0.05
Renderer::flushRenderPassCommands                       162       3.6     0.02     0.07
AtlasTextOp                                             552       3.5     0.01     0.06
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.4     0.04     0.06
RenderPassCommandBufferHelper::flushToPrimary           162       3.4     0.02     0.07
SecondaryCommandBuffer::executeCommands                 244       2.9     0.01     0.07
PathStencilCoverOp                                      162       2.7     0.02     0.05
syncFrameState                                           81       2.6     0.03     0.06
prepareTree                                              81       2.3     0.03     0.05
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     52       1.9     0.04     0.05
CircularRRectOp                                         640       1.7     0.00     0.01
Renderer::flushOutsideRPCommands                         82       1.5     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.01     0.01
DrawAtlasPathOp                                         532       1.2     0.00     0.02
importBuffer                                             81       1.1     0.01     0.02
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
query                                                  1863       1.1     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.01     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
egl::Surface::prepareSwap                               162       0.7     0.00     0.01
FillRRectOp                                             162       0.6     0.00     0.02
CommandQueue::queueSubmit                               162       0.6     0.00     0.01
CircleOp                                                134       0.5     0.00     0.01
